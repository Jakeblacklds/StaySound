"""Fetch references and separate vocals for every song in songs.json.

  python3 prepare.py

Idempotent. lyricsplus rate-limits hard (403/429): requests go through curl,
spaced 12 s apart. Demucs runs with the app's own runtime and model.
"""
import json
import os
import subprocess
import time

from common import DATA, DEMUCS_PY, MUSIC, SONGS


def curl_json(url, params, destination):
    args = ["curl", "-s", "-m", "40", "-G", "-A", "StaySound lyric sync eval", "-o", str(destination),
            "-w", "%{http_code}"]
    for key, value in params.items():
        args += ["--data-urlencode", f"{key}={value}"]
    code = subprocess.run(args + [url], capture_output=True, text=True).stdout
    if code != "200":
        destination.unlink(missing_ok=True)
    return code


def duration(path):
    out = subprocess.run(["afinfo", str(path)], capture_output=True, text=True).stdout
    return next((float(line.split()[2]) for line in out.splitlines() if "estimated duration" in line), None)


for folder in ("refs", "lrc", "stems"):
    (DATA / folder).mkdir(parents=True, exist_ok=True)

for song_id, song in SONGS.items():
    source = MUSIC / song["file"]
    ref = DATA / "refs" / f"{song_id}.json"
    if not ref.exists():
        print(song_id, "lyricsplus", curl_json("https://lyricsplus.binimum.org/v2/lyrics/get",
                                               {"title": song["title"], "artist": song["artist"]}, ref), flush=True)
        time.sleep(12)
    lrc = DATA / "lrc" / f"{song_id}.json"
    if not lrc.exists():
        print(song_id, "lrclib", curl_json("https://lrclib.net/api/get", {
            "track_name": song["title"], "artist_name": song["artist"], "duration": round(duration(source) or 0)}, lrc),
            flush=True)
        time.sleep(2)
    if ref.exists():
        data = json.loads(ref.read_text())
        minutes, seconds = data["metadata"]["totalDuration"].split(":")
        apple = float(minutes) * 60 + float(seconds)
        local = duration(source)
        print(f"{song_id}: {data['type']} reference, Apple {apple:.3f}s, local {local:.3f}s, "
              f"diff {1000 * (local - apple):+.0f} ms")
    if not list((DATA / "stems" / song_id).glob("htdemucs/*/vocals.flac")):
        env = {**os.environ, "PATH": f"{DEMUCS_PY.parent}:{os.environ['PATH']}"}
        subprocess.run([str(DEMUCS_PY), "-m", "demucs", "--two-stems=vocals", "-n", "htdemucs", "--flac",
                        "-d", "mps", "-o", str(DATA / "stems" / song_id), str(source)],
                       env=env, check=True, capture_output=True)
        print(song_id, "separated", flush=True)
