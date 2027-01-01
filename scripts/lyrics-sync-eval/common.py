"""Shared paths, reference parsing and scoring for the lyric sync eval.

The reference is Apple's human word timing (lyricsplus "Word" TTML) on songs
whose local file is the same master as Apple's. Only word onsets are scored:
Apple word ends are simply the next word's start.
"""
import difflib
import json
import math
import os
import pathlib
import re
import statistics
import unicodedata

HERE = pathlib.Path(__file__).resolve().parent
REPO = pathlib.Path(os.environ.get("PIPELINE_REPO", HERE.parent.parent))
DATA = pathlib.Path(os.environ.get("LYRICS_EVAL_DATA", pathlib.Path.home() / "Library/Caches/staysound-lyrics-eval"))
MUSIC = pathlib.Path(os.environ.get("MUSIC_ROOT", pathlib.Path.home() / "Documents/Musica"))
SONGS = {song["id"]: song for song in json.loads((HERE / "songs.json").read_text())}

APP_SUPPORT = pathlib.Path.home() / "Library/Application Support/com.staysound.desktop"
APP_CACHE = pathlib.Path.home() / "Library/Caches/com.staysound.desktop"
DEMUCS_PY = APP_SUPPORT / "demucs-runtime/bin/python3"
MFA_PY = pathlib.Path(os.environ.get("MFA_PY", APP_CACHE / "mfa-runtime/bin/python"))
EXP_ROOT = APP_SUPPORT / "lyrics-experimental"
EXP_PY = EXP_ROOT / "runtime/bin/python"


def vocals(song_id):
    return next((DATA / "stems" / song_id).glob("htdemucs/*/vocals.flac"))


def norm(text):
    text = unicodedata.normalize("NFKD", text.lower().replace("’", "'"))
    return re.sub(r"[^\w']", "", "".join(c for c in text if not unicodedata.combining(c)))


def reference_words(song_id):
    data = json.loads((DATA / "refs" / f"{song_id}.json").read_text())
    if data.get("type") != "Word":
        raise ValueError(f"{song_id}: expected a Word reference, got {data.get('type')!r}")
    words = []
    for line_index, line in enumerate(data["lyrics"]):
        current = None
        for piece in line.get("syllabus") or []:
            if current is None:
                current = {"text": piece["text"], "start": piece["time"], "line": line_index}
            else:
                current["text"] += piece["text"]
            # Apple splits words into syllables without a trailing space.
            if piece["text"].endswith(" "):
                words.append(current)
                current = None
        if current:
            words.append(current)
    return [word for word in words if norm(word["text"])]


def lyric_words(lyrics):
    return [{"text": w["text"], "start": w["startMs"], "end": w["endMs"]}
            for line in lyrics["lines"] for w in line["words"] if norm(w["text"])]


def matched(reference, hypothesis):
    a, b = [norm(w["text"]) for w in reference], [norm(w["text"]) for w in hypothesis]
    pairs = []
    for block in difflib.SequenceMatcher(None, a, b, autojunk=False).get_matching_blocks():
        pairs += [(reference[block.a + k], hypothesis[block.b + k]) for k in range(block.size)]
    return pairs


def stats(errors):
    if not errors:
        return {}
    absolute = sorted(abs(e) for e in errors)
    share = lambda limit: round(100 * sum(e < limit for e in absolute) / len(absolute))
    return {"n": len(absolute), "median": round(statistics.median(absolute)),
            "p90": round(absolute[math.ceil(0.9 * len(absolute)) - 1]),
            "p95": round(absolute[math.ceil(0.95 * len(absolute)) - 1]),
            ">=500": sum(e >= 500 for e in absolute),
            "<50": share(50), "<100": share(100), "<200": share(200), "bias": round(statistics.median(errors))}


def onset_errors(song_id, lyrics):
    return [h["start"] - r["start"] for r, h in matched(reference_words(song_id), lyric_words(lyrics))]
