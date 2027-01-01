# Historical baseline for the offline comparison only.

import json
import pathlib
import pyphen
import re
import shutil
import subprocess
import sys

vocals_path, input_path, output_path, job_root, language, mode = sys.argv[1:7]
keep_word_edges = mode == "phones-only"
job = pathlib.Path(job_root)
corpora = job / "corpora"
aligned = job / "aligned"
temporary = job / "temporary"
for folder in (corpora, aligned, temporary):
    if folder.exists():
        shutil.rmtree(folder)
aligned.mkdir(parents=True)
temporary.mkdir(parents=True)

with open(input_path, encoding="utf-8") as handle:
    lyrics = json.load(handle)

def clean_token(value):
    return re.sub(r"[^\wáéíóúüñ']+", "", value.lower(), flags=re.UNICODE)

SPANISH_WORDS = {
    "algo", "alguien", "años", "aqui", "asi", "aunque", "cada", "como", "cuando",
    "de", "del", "el", "ella", "en", "eres", "esta", "este", "esto", "habia",
    "hasta", "la", "las", "le", "lejos", "lo", "los", "mano", "mas", "me", "mi",
    "miedo", "nadie", "no", "nos", "otra", "para", "pero", "por", "porque", "que",
    "quiero", "si", "siempre", "sin", "te", "tengo", "todo", "tu", "una", "vez",
    "volver", "ya", "yo",
}
ENGLISH_WORDS = {
    "a", "again", "all", "and", "are", "away", "be", "because", "but", "can",
    "close", "day", "did", "do", "eyes", "feel", "for", "found", "from", "had",
    "her", "here", "hold", "i", "i'm", "if", "in", "inside", "is", "it", "just",
    "know", "left", "love", "me", "my", "no", "not", "of", "on", "one", "that",
    "the", "there", "this", "till", "to", "trust", "was", "when", "with", "without",
    "you", "your",
}

def detect_line_language(value, fallback=None):
    lowered = str(value or "").lower()
    folded = lowered.translate(str.maketrans("áéíóúü", "aeiouu"))
    tokens = re.findall(r"[a-zñ']+", folded)
    spanish = 2 if re.search(r"[áéíóúüñ¿¡]", lowered) else 0
    english = 0
    for token in tokens:
        spanish += int(token in SPANISH_WORDS)
        english += int(token in ENGLISH_WORDS)
    if spanish >= english + 1:
        return "es"
    if english >= spanish + 1:
        return "en"
    return fallback

lyrics_lines = lyrics.get("lines", [])
detected_languages = []
previous_language = language if language in ("en", "es") else None
for line in lyrics_lines:
    explicit = line.get("language") if line.get("language") in ("en", "es") else None
    detected = language if language in ("en", "es") else explicit or detect_line_language(line.get("text", ""), previous_language)
    if detected:
        previous_language = detected
    detected_languages.append(detected)
following_language = None
for index in range(len(detected_languages) - 1, -1, -1):
    if detected_languages[index]:
        following_language = detected_languages[index]
    else:
        detected_languages[index] = following_language or "en"

offsets = {}
clip_ends = {}
line_languages = {}
for index, line in enumerate(lyrics_lines):
    words = line.get("words") or []
    if not words:
        continue
    line_language = detected_languages[index] or "en"
    line["language"] = line_language
    start_ms = max(0, int(words[0].get("startMs", line.get("startMs", 0))))
    # Give MFA a small onset margin only where the preceding lyric leaves room.
    # Including a previous held vowel can attach it to this line's first phone.
    previous_words = (lyrics_lines[index - 1].get("words") or []) if index else []
    previous_end = int(previous_words[-1]["endMs"]) if previous_words else 0
    # A first word Whisper never heard is placed from a provider cue, and
    # crowd-sourced cues often trail the singer; give MFA room to find it.
    onset_margin = 180 if float(words[0].get("confidence", 0) or 0) > 0 else 900
    start_ms = min(start_ms, max(0, start_ms - onset_margin, previous_end))
    end_ms = int(words[-1].get("endMs", line.get("endMs", start_ms + 500)))
    if index + 1 < len(lyrics["lines"]):
        following = lyrics["lines"][index + 1].get("words") or []
        if following:
            next_start = int(following[0].get("startMs", end_ms + 400))
            end_ms = min(end_ms + 320, max(end_ms, next_start - 80))
    else:
        end_ms += 320
    end_ms = max(start_ms + 180, end_ms)
    stem = f"line_{index:04d}"
    corpus = corpora / line_language / "staysound"
    corpus.mkdir(parents=True, exist_ok=True)
    wav = corpus / f"{stem}.wav"
    lab = corpus / f"{stem}.lab"
    transcript = " ".join(clean_token(word.get("text", "")) for word in words).strip()
    lab.write_text(transcript, encoding="utf-8")
    subprocess.run([
        "ffmpeg", "-hide_banner", "-loglevel", "error", "-ss", f"{start_ms / 1000:.3f}",
        "-t", f"{(end_ms - start_ms) / 1000:.3f}", "-i", vocals_path,
        "-ac", "1", "-ar", "16000", "-sample_fmt", "s16", str(wav), "-y",
    ], check=True)
    offsets[stem] = start_ms
    clip_ends[stem] = end_ms
    line_languages[stem] = line_language

languages_used = sorted(set(line_languages.values()))
for current_language in languages_used:
    corpus_root = corpora / current_language
    aligned_root = aligned / current_language
    temporary_root = temporary / current_language
    model = "spanish_mfa" if current_language == "es" else "english_mfa"
    command = [
        str(pathlib.Path(sys.executable).with_name("mfa")), "align_hf", str(corpus_root),
        model, str(aligned_root), "--use_g2p", "--output_format", "json", "--single_speaker",
        "--clean", "--overwrite", "--temporary_directory", str(temporary_root),
    ]
    if current_language == "es":
        command.extend(["--dialect", "spanish_latin_america_mfa"])
    subprocess.run(command, check=True)

def warp_syllables_to_word(word, old_start, old_end):
    """Keep every internal syllable boundary valid after moving word edges."""
    syllables = word.get("syllables") or []
    if not syllables:
        return
    new_start, new_end = int(word["startMs"]), int(word["endMs"])
    count = len(syllables)
    source_duration = max(1, old_end - old_start)
    boundaries = [new_start]
    for index, syllable in enumerate(syllables[:-1]):
        relative = (int(syllable.get("endMs", old_end)) - old_start) / source_duration
        proposed = round(new_start + (new_end - new_start) * max(0.0, min(1.0, relative)))
        minimum = boundaries[-1] + 1
        maximum = new_end - (count - index - 1)
        boundaries.append(max(minimum, min(maximum, proposed)))
    boundaries.append(new_end)
    for index, syllable in enumerate(syllables):
        syllable["startMs"] = boundaries[index]
        syllable["endMs"] = boundaries[index + 1]
        syllable.pop("notes", None)
        syllable.pop("sustained", None)
        syllable.pop("timingConfidence", None)

aligned_count = 0
for index, line in enumerate(lyrics.get("lines", [])):
    stem = f"line_{index:04d}"
    word_language = line_languages.get(stem, line.get("language", "en"))
    result_files = list((aligned / word_language).rglob(f"{stem}.json"))
    if not result_files:
        continue
    data = json.loads(result_files[0].read_text(encoding="utf-8"))
    word_entries = [entry for entry in data["tiers"]["words"]["entries"] if entry[2] not in ("<eps>", "", "spn")]
    phone_entries = [entry for entry in data["tiers"]["phones"]["entries"] if entry[2] not in ("sil", "<eps>")]
    target_words = line.get("words") or []
    if len(word_entries) != len(target_words):
        continue
    offset = offsets[stem] / 1000
    line_window_start = min(offsets[stem], int(line.get("startMs", target_words[0].get("startMs", 0))))
    line_window_end = int(line.get("endMs", target_words[-1].get("endMs", line_window_start + 500)))
    clip_start, clip_end = offsets[stem], clip_ends[stem]
    # Decide every word before writing any: MFA's own intervals never overlap,
    # so a neighbour's stale Whisper time must not veto a measured edge.
    measured = []
    for target, entry in zip(target_words, word_entries):
        begin, end, _ = entry
        word_phones = [(p[0], p[1], p[2]) for p in phone_entries if (p[0] + p[1]) / 2 >= begin and (p[0] + p[1]) / 2 <= end]
        mfa_start = round((begin + offset) * 1000)
        mfa_end = round((end + offset) * 1000)
        original = (int(target.get("startMs", mfa_start)), int(target.get("endMs", mfa_end)))
        interval = trusted_word_interval(
            *original, mfa_start, mfa_end, clip_start, clip_end, word_phones, word_language,
        ) if clean_token(entry[2]) == clean_token(target.get("text", "")) else None
        if keep_word_edges and interval is not None:
            # Word edges were already chosen by a stronger aligner; MFA only
            # contributes phones where it independently agrees with them.
            agrees = abs(interval[0] - original[0]) <= 180 and abs(interval[1] - original[1]) <= 350
            interval = original if agrees else None
        measured.append((interval, word_phones))
    # An unmeasured word yields to measured neighbours; it never pushes a
    # measured edge, and is never squeezed to a flash between two of them.
    intervals = [list(interval) if interval is not None else None for interval, _ in measured]
    fill_gaps(intervals, target_words)
    widen_short_words(intervals)
    for target, span, (interval, word_phones) in zip(target_words, intervals, measured):
        target["startMs"], target["endMs"] = span
        begin = target["startMs"] / 1000 - offset
        end = target["endMs"] / 1000 - offset
        if interval is not None:
            target["measured"] = True
            # Keep measured phone times. Stretching rejected MFA intervals into
            # Whisper slots invents syllable timing even when the words agree.
            word_phones = [(max(begin, a), min(end, b), label)
                           for a, b, label in word_phones if b > begin and a < end]
        else:
            word_phones = []
        local_syllables = make_syllables(target.get("text", ""), begin, end, word_phones, word_language)
        for syllable in local_syllables:
            syllable["startMs"] += round(offset * 1000)
            syllable["endMs"] += round(offset * 1000)
        target["syllables"] = local_syllables
        aligned_count += 1
    for word_index in range(len(target_words) - 1):
        current_word, next_word = target_words[word_index], target_words[word_index + 1]
        if current_word["endMs"] > next_word["startMs"]:
            current_old_start, current_old_end = current_word["startMs"], current_word["endMs"]
            next_old_start, next_old_end = next_word["startMs"], next_word["endMs"]
            safe_low = current_word["startMs"] + 30
            safe_high = next_word["endMs"] - 30
            if safe_low <= safe_high:
                if next_word.get("measured"):
                    preferred = next_word["startMs"]
                elif current_word.get("measured"):
                    preferred = current_word["endMs"]
                else:
                    preferred = round((current_word["endMs"] + next_word["startMs"]) / 2)
                boundary = max(safe_low, min(safe_high, preferred))
                current_word["endMs"] = boundary
                next_word["startMs"] = boundary
                warp_syllables_to_word(current_word, current_old_start, current_old_end)
                warp_syllables_to_word(next_word, next_old_start, next_old_end)
    for word in target_words:
        word.pop("measured", None)
    line["startMs"] = min(line_window_start, target_words[0]["startMs"])
    line["endMs"] = max(line_window_end, target_words[-1]["endMs"])

word_count = sum(len(line.get("words") or []) for line in lyrics.get("lines", []))
if word_count and aligned_count / word_count < 0.65:
    raise RuntimeError(f"MFA aligned only {aligned_count} of {word_count} words")
for line_index in range(len(lyrics.get("lines", [])) - 1):
    current_line, next_line = lyrics["lines"][line_index], lyrics["lines"][line_index + 1]
    overlap_ms = current_line.get("endMs", 0) - next_line.get("startMs", 0)
    # Providers may intentionally overlap consecutive lyric lines for backing or
    # call-and-response vocals. Preserve those ranges; only clean up tiny timing
    # collisions introduced by rounding during alignment.
    if overlap_ms <= 0 or overlap_ms > 250:
        continue
    last_word = (current_line.get("words") or [])[-1]
    first_word = (next_line.get("words") or [])[0]
    safe_low = last_word["startMs"] + 30
    safe_high = first_word["endMs"] - 30
    if safe_low > safe_high:
        continue
    boundary = max(safe_low, min(safe_high, round((last_word["endMs"] + first_word["startMs"]) / 2)))
    last_word["endMs"] = boundary
    current_line["endMs"] = boundary
    first_word["startMs"] = boundary + 1
    next_line["startMs"] = boundary + 1
    if last_word.get("syllables"):
        last_word["syllables"][-1]["endMs"] = boundary
    if first_word.get("syllables"):
        first_word["syllables"][0]["startMs"] = boundary + 1
lyrics["alignment"] = "mfa-bilingual-phoneme-v3" if len(languages_used) > 1 else "mfa-phoneme-v3"
with open(output_path, "w", encoding="utf-8") as handle:
    json.dump(lyrics, handle, ensure_ascii=False)
