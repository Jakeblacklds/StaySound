"""Compare aligners on a fixed JamendoLyrics sample. Never send reference times to a model."""
import argparse
import csv
import json
import math
from pathlib import Path
import sys
import time

from common import DATA, REPO, stats

ROOT = DATA / "pilot"
TRACKS = {
    "hila": ("HILA_-_Give_Me_the_Same", "en"),
    "palabras": ("Palabras_-_Javier_Gomez_Bello", "es"),
    "wordsmith": ("Wordsmith_-_The_Statement", "en"),
    "recuerdo": ("Te_Recuerdo_-_Wilson_Way", "es"),
    "peyote": ("Kinematic_-_Peyote", "en"),
    "esencia": ("Esencia_-_NandoMalo_", "es"),
    "badside": ("Rxbyn_-_Bad_Side", "en"),
    "quiero": ("Quiero_y_Puedo_-_Nacidos_de_la_Tierra", "es"),
}


def reference(name):
    tokens = (ROOT / f"{name}.words.txt").read_text().splitlines()
    with (ROOT / f"{name}.csv").open() as source:
        rows = list(csv.DictReader(source))
    if not tokens or len(tokens) != len(rows):
        raise ValueError(f"{name}: inconsistent annotations")
    lines, current = [], []
    for token, row in zip(tokens, rows):
        current.append(token)
        if math.isfinite(float(row["line_end"])):
            lines.append({"text": " ".join(current)})
            current = []
    if current:
        lines.append({"text": " ".join(current)})
    starts = [round(float(r["word_start"]) * 1000) for r in rows]
    # End labels are meaningful before a pause, not between connected words.
    ends = {}
    for i, row in enumerate(rows[:-1]):
        end = float(row["line_end"])
        if math.isfinite(end) and starts[i + 1] - round(end * 1000) >= 400:
            ends[i] = round(end * 1000)
    return tokens, lines, starts, ends


def stem(name):
    return ROOT / "stems" / "htdemucs" / name / "vocals.flac"


def baseline(key, name, lines, directory, bundle):
    """Run the desktop scripts with the reviewed, untimed text, including pYIN."""
    import harness
    tag = directory.parent.name
    phrases = directory / "phrases.json"
    phrases.write_text(json.dumps(lines))
    draft = directory / "draft.json"
    if not draft.exists():
        harness.transcribe(stem(name), draft, phrases, bundle, timed=False)
    retimed = directory / "retimed.json"
    if not retimed.exists():
        harness.run(["node", str(bundle), "plain", str(draft), str(phrases), str(retimed)])
    match = json.loads(retimed.read_text())["textMatch"]
    print(key, "text match", round(match, 3), flush=True)
    if match < 0.38:
        raise ValueError("Text rejected by desktop match threshold")
    harness.stage_mfa(key, tag, stem(name))
    print(key, "MFA done", flush=True)
    harness.stage_exp(key, tag, stem(name))


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("mode", choices=["desktop", "mix", "vocals", "music", "integrated"])
    parser.add_argument("songs", nargs="*")
    parser.add_argument("--tag", default="jamendo-v1")
    parser.add_argument("--assets", type=Path, default=ROOT)
    parser.add_argument("--ffmpeg", default="ffmpeg")
    args = parser.parse_args()
    if args.mode == "desktop":
        import harness
        bundle = harness.node_bundle()
    else:
        sys.path.insert(0, str(REPO / "src-tauri/python"))
        from music_alignment import decode, read_audio, run
        from music_inference import SingingAligner
        if args.mode != "integrated":
            model = SingingAligner(args.assets, music=args.mode == "music")
    for key in args.songs or list(TRACKS):
        name, _ = TRACKS[key]
        tokens, lines, times, _ = reference(name)
        directory = DATA / "runs" / args.tag / key
        directory.mkdir(parents=True, exist_ok=True)
        start = time.monotonic()
        print(key, args.mode, flush=True)
        if args.mode == "desktop":
            baseline(key, name, lines, directory, bundle)
        elif args.mode == "integrated":
            output = directory / "integrated.json"
            if not output.exists():
                for line in lines:
                    line.update(startMs=0, endMs=0, words=[
                        dict(text=w, startMs=0, endMs=0, confidence=0) for w in line["text"].split()
                    ])
                source = directory / "integrated-input.json"
                source.write_text(json.dumps(dict(language=TRACKS[key][1], model="known-text", lines=lines)))
                run(args.ffmpeg, ROOT / f"{name}.mp3", source, output, args.assets)
        else:
            output = directory / f"{args.mode}.json"
            if not output.exists():
                audio = stem(name) if args.mode == "vocals" else ROOT / f"{name}.mp3"
                lead, _ = model.emissions(read_audio(args.ffmpeg, audio))
                edges = decode(lead, tokens, model.vocab, model.music)
                output.write_text(json.dumps(edges))
            edges = json.loads(output.read_text())
            if len(edges) != len(tokens):
                raise ValueError(f"{key}: incomplete CTC output")
            print(stats([s - t for (s, _), t in zip(edges, times)]))
        print(key, round(time.monotonic() - start, 1), "s", flush=True)


if __name__ == "__main__":
    main()
