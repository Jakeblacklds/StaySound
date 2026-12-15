"""Whole-song alignment of known lyrics. Only local audio and verified model files."""
from collections import Counter
import gc
import json
import math
import pathlib
import subprocess
import sys
import unicodedata

if __package__:
    from .music_models import install, progress
else:
    from music_models import install, progress

FRAME_MS = 20
MIN_MS = 40
REVIEW_MS = 150
# Fixed calibration from the two development songs. HILA and Palabras from JamendoLyrics.
MUSIC_SHIFT = -40
SYLLA_SHIFT = 80


def normalize(text):
    text = unicodedata.normalize("NFKC", text).lower().replace("’", "'").replace("ʼ", "'")
    return "".join(c for c in text if c.isalnum() or c == "'" or unicodedata.category(c).startswith("M")).strip("'")


def encode(tokens, vocab, music):
    normalized = [normalize(t) for t in tokens]
    if not all(normalized):
        raise ValueError("Hay una palabra sin caracteres cantables. Revisa los signos sueltos.")
    sequence = "|".join(normalized)
    if music:
        sequence = "|" + sequence + "|"
    if any(c not in vocab for c in sequence):
        raise ValueError("La letra contiene caracteres fuera del vocabulario musical.")
    return [vocab[c] for c in sequence], [len(t) for t in normalized]


def decode(emissions, tokens, vocab, music=False, characters=None):
    import torch
    from torchaudio.functional import forced_align, merge_tokens
    sequence, sizes = encode(tokens, vocab, music)
    # torchaudio allocates a trellis proportional to frames times target length.
    required = len(sequence) + sum(a == b for a, b in zip(sequence, sequence[1:]))
    if required > len(emissions) or len(sequence) * len(emissions) > 100_000_000:
        raise ValueError("La duración y la cantidad de texto no permiten una alineación segura.")
    ids = torch.tensor([sequence], dtype=torch.int32)
    path, scores = forced_align(emissions.unsqueeze(0), ids, blank=vocab["<blank>"])
    spans = merge_tokens(path[0], scores[0])
    if [s.token for s in spans] != sequence:
        raise ValueError("El modelo no cubrió todas las palabras.")
    edges, cursor = [], int(music)
    for size in sizes:
        last = cursor + size - 1
        edges.append((spans[cursor].start * FRAME_MS, spans[last].end * FRAME_MS))
        if characters is not None:
            characters.append([s.start * FRAME_MS for s in spans[cursor:last + 1]])
        cursor = last + 2
    return edges


def read_audio(ffmpeg, source):
    import numpy as np
    raw = subprocess.check_output([str(ffmpeg), "-nostdin", "-v", "error", "-i", str(source),
                                   "-vn", "-ac", "1", "-ar", "16000", "-t", "901", "-f", "f32le", "-"])
    samples = np.frombuffer(raw, dtype="<f4")
    if len(samples) > 900 * 16000:
        raise ValueError("El motor musical admite hasta 15 minutos por canción.")
    if len(samples) < 3200 or not np.isfinite(samples).all() or np.abs(samples).max() < 1e-6:
        raise ValueError("No encontré audio válido para sincronizar.")
    return samples


class SingingAligner:
    def __init__(self, root, music=False, backing=False):
        import torch
        from transformers import SeamlessM4TFeatureExtractor, Wav2Vec2BertForCTC
        self.music = music
        model_dir = root / ("music" if music else "sylla")
        self.vocab = json.loads((model_dir / "vocab.json").read_text())
        self.features = SeamlessM4TFeatureExtractor.from_pretrained(model_dir, local_files_only=True)
        self.device = "mps" if torch.backends.mps.is_available() else "cpu"
        self.model = Wav2Vec2BertForCTC.from_pretrained(
            model_dir, local_files_only=True, use_safetensors=True,
        ).eval().to(self.device)
        self.background = None
        if backing:
            from safetensors.torch import load_file
            self.background = torch.nn.Linear(self.model.config.hidden_size, len(self.vocab))
            self.background.load_state_dict(load_file(str(model_dir / "bg_head.safetensors")))
            self.background.eval().to(self.device)

    def emissions(self, samples, notify=None):
        import numpy as np
        import torch
        # Discard two seconds of context at each internal seam, then decode once.
        frame, core, pad = 320, 1000, 100
        frames = math.ceil(len(samples) / frame)
        samples = np.pad(samples, (0, frames * frame + 400 - len(samples)))
        lead, backing = [], []
        with torch.inference_mode():
            for start in range(0, frames, core):
                end = min(start + core, frames)
                left, right = max(start - pad, 0), min(end + pad, frames)
                clip = samples[left * frame:right * frame + 400]
                batch = self.features(clip, sampling_rate=16000, return_tensors="pt").to(self.device)
                if self.background is not None:
                    hidden = self.model.wav2vec2_bert(**batch).last_hidden_state
                    logits = self.model.lm_head(hidden)
                    backing.append(self.background(hidden)[0, start-left:end-left].float().cpu())
                else:
                    logits = self.model(**batch).logits
                lead.append(logits[0, start-left:end-left].float().cpu())
                if notify:
                    notify(end / frames)

        def finish(chunks):
            result = torch.cat(chunks)
            if len(result) != frames or not torch.isfinite(result).all():
                raise ValueError("El modelo devolvió datos acústicos incompletos.")
            return result.log_softmax(-1)
        return finish(lead), finish(backing) if backing else None


def fuse(music, sylla, duration):
    if not music or len(music) != len(sylla):
        raise ValueError("Los modelos no coinciden en el número de palabras.")
    starts = [max(0, round((m[0] + MUSIC_SHIFT + s[0] + SYLLA_SHIFT) / 2))
              for m, s in zip(music, sylla)]
    results = []
    for i, (start, m, s) in enumerate(zip(starts, music, sylla)):
        limit = starts[i + 1] if i + 1 < len(starts) else duration
        if limit - start < MIN_MS:
            raise ValueError("Los inicios quedaron demasiado juntos para separar las palabras.")
        end = min(limit, max(start + MIN_MS, s[1]))
        delta = abs(m[0] + MUSIC_SHIFT - s[0] - SYLLA_SHIFT)
        reason = "disagreement" if delta > REVIEW_MS else None
        if end - start == MIN_MS or end - start > 8000 or s[1] < start:
            reason = reason or "duration"
        results.append((start, end, delta, reason))
    return results


def assign(word, start, end, source, reason=None, delta=None):
    word.update(startMs=start, endMs=end, timingSource=source, syllables=[])
    for field in ("timingReview", "timingDeltaMs", "syllabic"):
        word.pop(field, None)
    if reason:
        word["timingReview"] = reason
    if delta is not None:
        word["timingDeltaMs"] = delta


def apply_alignment(lyrics, music, sylla, duration, background=None, vocab=None):
    lines = lyrics["lines"]
    lead = [w for line in lines for w in line["words"] if not w.get("background")]
    spans = fuse(music, sylla, duration)
    if len(spans) != len(lead):
        raise ValueError("La secuencia vocal no coincide con la letra.")
    for word, (start, end, delta, reason) in zip(lead, spans):
        assign(word, start, end, "music-sylla", reason, delta)

    # Backing vocals can overlap the lead. Decode them independently within
    # the corresponding phrase so a repeated echo cannot jump to another verse.
    phrases = [tuple(normalize(w["text"]) for w in line["words"] if not w.get("background"))
               for line in lines]
    counts = Counter(phrases)
    previous_end = 0
    for line, phrase in zip(lines, phrases):
        main = [w for w in line["words"] if not w.get("background")]
        echo = [w for w in line["words"] if w.get("background")]
        if not main:
            raise ValueError("Cada línea necesita una voz principal.")
        if len(phrase) >= 3 and counts[phrase] > 1:
            for word in main:
                if word.get("timingReview") == "disagreement":
                    word["timingReview"] = "repeat"
        if echo:
            left = max(previous_end, main[0]["startMs"] - 500, 0) // FRAME_MS
            right = min(duration, main[-1]["endMs"] + 1500) // FRAME_MS
            if background is None or right <= left:
                raise ValueError("No se pudo separar el coro de la voz principal.")
            offsets = decode(background[left:right], [w["text"] for w in echo], vocab)
            for i, (word, (a, b)) in enumerate(zip(echo, offsets)):
                start = left * FRAME_MS + a
                limit = left * FRAME_MS + offsets[i + 1][0] if i + 1 < len(echo) else right * FRAME_MS
                end = min(limit, max(start + MIN_MS, left * FRAME_MS + b))
                if end - start < MIN_MS:
                    raise ValueError("El coro necesita revisión manual.")
                assign(word, start, end, "sylla-background", "backing")
            previous_end = echo[-1]["endMs"]
        line.update(startMs=min(w["startMs"] for w in line["words"]),
                    endMs=max(w["endMs"] for w in line["words"]))
    words = [w for line in lines for w in line["words"]]
    review = sum(bool(w.get("timingReview")) for w in words)
    lyrics.update(alignment="music-ctc-sylla-v1", acousticModel="music-ctc+sylla-600m-v1",
                  alignmentNotes=[f"Music-CTC + Sylla · {len(words)} palabras · {review} por revisar."])
    return lyrics


def scan_update(fraction, total_ms, previous, line_ids):
    """Report the completed chunk. Only the second pass has provisional word times."""
    elapsed = round(fraction * total_ms)
    start = max(0, ((elapsed - 1) // 20000) * 20000)
    candidates = [i for i, (a, _) in enumerate(previous) if start <= a < elapsed]
    line = line_ids[candidates[len(candidates)//2]] if candidates else None
    return {"elapsedMs": elapsed, "totalMs": total_ms,
            "pass": 2 if previous else 1, "line": line}


def align_draft(ffmpeg, source, lyrics, assets, vocals=None):
    import torch
    torch.set_num_threads(4)
    root = pathlib.Path(assets)
    words = [w for line in lyrics["lines"] for w in line["words"]]
    tokens = [w["text"] for w in words if not w.get("background")]
    if not tokens or any(not normalize(w["text"]) for w in words):
        raise ValueError("Revisa la letra. Hay signos sueltos o falta la voz principal.")
    install(root)
    samples = read_audio(ffmpeg, source)
    chars = {True: [], False: []}
    first = []
    line_ids = [i for i, line in enumerate(lyrics["lines"]) for w in line["words"]
                if not w.get("background")]
    for music in (True, False):
        name, start = ("Music-CTC", 0.49) if music else ("Sylla", 0.73)
        progress(start, f"Cargando {name}…")
        model = SingingAligner(root, music, not music and len(words) != len(tokens))
        vocab = model.vocab
        encode([w["text"] for w in words], vocab, music)
        def report(p):
            value = start + p * 0.22
            detail = f"{name} · Analizando la canción · {p:.0%}"
            if __name__ == "__main__":
                scan = scan_update(p, len(samples) // 16, first, line_ids)
                print(json.dumps(dict(progress=value, detail=detail, scan=scan)), flush=True)
            else:
                progress(value, detail)

        lead, background = model.emissions(samples, report)
        edges = decode(lead, tokens, vocab, music, chars[music])
        if music:
            first = edges
        del model, lead
        gc.collect()
        if torch.backends.mps.is_available():
            torch.mps.empty_cache()
    progress(0.97, "Comprobando entradas, finales y coros…")
    if __package__:
        from .music_phrasing import refine
    else:
        from music_phrasing import refine
    parts = [[s["text"] for s in w.get("syllables", [])] for w in words if not w.get("background")]
    result = apply_alignment(lyrics, first, edges, len(samples) // 16, background, vocab)
    progress(0.98, "Midiendo pausas, notas sostenidas y sílabas…")
    voice = None
    if vocals:
        try:
            candidate = read_audio(ffmpeg, vocals)
            if abs(len(candidate) - len(samples)) <= 800:
                voice = candidate
        except (OSError, ValueError, subprocess.CalledProcessError):
            pass
    anchors = [[round((m + MUSIC_SHIFT + s + SYLLA_SHIFT) / 2)
                if abs(m + MUSIC_SHIFT - s - SYLLA_SHIFT) <= REVIEW_MS else None
                for m, s in zip(left, right)] for left, right in zip(chars[True], chars[False])]
    refine(result, voice, parts, anchors, normalize, len(samples) // 16)
    return result


def run(ffmpeg, source, input_path, output_path, assets, vocals=None):
    lyrics = json.loads(pathlib.Path(input_path).read_text(encoding="utf-8"))
    result = align_draft(ffmpeg, source, lyrics, assets, vocals)
    pathlib.Path(output_path).write_text(json.dumps(result, ensure_ascii=False), encoding="utf-8")


if __name__ == "__main__":
    try:
        run(*sys.argv[1:])
    except (ValueError, RuntimeError) as error:
        sys.exit(str(error))
