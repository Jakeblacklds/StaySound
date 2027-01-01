"""Fetch pinned public test inputs into the local evaluation cache, never the app."""
import argparse
import hashlib
import os
import subprocess

from common import DEMUCS_PY
from jamendo import ROOT, TRACKS, stem

DATASET = "https://huggingface.co/datasets/jamendolyrics/jamendolyrics/resolve/de188c963fd4539bc769b3feb83582e5a9595e36"
MODELS = {
    "sylla": ("radiant-lyrics/sylla-600m-v1/resolve/0a228acf0c1351ad0e2734604ee921d497d861e8",
              "bc8d8e504eabec5538027623b376e3f560691c2fb134c1a8fc6081bd10e86716"),
    "music": ("mrfakename/w2v-bert-2.0-music-lyrics-ctc/resolve/1be91455793f86de803ac0707303a0998e423ce1",
              "4293e75411c7fca47d553a0237fefe37694bf004253e9e4fe6fd7c84483d5b9d"),
}


def fetch(url, dest, digest=None):
    dest.parent.mkdir(parents=True, exist_ok=True)
    source = dest
    if not dest.exists():
        source = dest.with_suffix(dest.suffix + ".partial")
        subprocess.run(["curl", "-fsSL", "--retry", "2", url, "-o", str(source)], check=True)
    if digest:
        sha = hashlib.sha256()
        with source.open("rb") as stream:
            for block in iter(lambda: stream.read(1024 * 1024), b""):
                sha.update(block)
        if sha.hexdigest() != digest:
            raise ValueError(f"Checksum mismatch: {source}")
    if source != dest:
        source.replace(dest)


def prepare(models, separate):
    fetch(f"{DATASET}/JamendoLyrics.csv", ROOT / "songs.csv")
    for name, lang in TRACKS.values():
        for remote in (f"subsets/{lang}/mp3/{name}.mp3", f"lyrics/{name}.words.txt", f"annotations/words/{name}.csv"):
            fetch(f"{DATASET}/{remote}", ROOT / remote.split("/")[-1])
    for model in models:
        repo, checksum = MODELS[model]
        files = ["config.json", "vocab.json", "preprocessor_config.json", "README.md", "model.safetensors"]
        if model == "sylla":
            files.extend(["LICENSE", "NOTICE"])
        for filename in files:
            fetch(f"https://huggingface.co/{repo}/{filename}", ROOT / model / filename,
                  checksum if filename == "model.safetensors" else None)
    if separate:
        songs = [str(ROOT / f"{name}.mp3") for name, _ in TRACKS.values() if not stem(name).is_file()]
        if songs:
            subprocess.run([str(DEMUCS_PY), "-m", "demucs", "--two-stems=vocals", "-n", "htdemucs",
                            "--flac", "-d", "mps", "-o", str(ROOT / "stems"), *sorted(songs)],
                           env={**os.environ, "PATH": f"{DEMUCS_PY.parent}:{os.environ['PATH']}"}, check=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--models", choices=MODELS, nargs="+", default=[])
    parser.add_argument("--separate", action="store_true")
    args = parser.parse_args()
    prepare(args.models, args.separate)
