"""python3 summarize.py TAG [TAG...] [--stage exp] -> pooled onset error per tag."""
import json
import sys

from common import DATA, SONGS, onset_errors, stats

args = sys.argv[1:]
stage = "exp"
if "--stage" in args:
    stage = args.pop(args.index("--stage") + 1); args.remove("--stage")
for tag in args:
    pooled = {"all": [], "en": [], "es": []}
    per_song = []
    for song_id, song in SONGS.items():
        path = DATA / "runs" / tag / song_id / f"{stage}.json"
        if not path.exists() or not (DATA / "refs" / f"{song_id}.json").exists():
            continue
        errors = onset_errors(song_id, json.loads(path.read_text()))
        pooled["all"] += errors
        pooled[song["lang"]] += errors
        s = stats(errors)
        per_song.append(f"{song_id}:{s['median']}/{s['p90']}")
    a, en, es = (stats(pooled[k]) for k in ("all", "en", "es"))
    if not a:
        continue
    print(f"{tag:14s} {stage:7s} n {a['n']:4d}  median {a['median']:3d}  p90 {a['p90']:4d}  <50 {a['<50']:2d}%  "
          f"<100 {a['<100']:2d}%  bias {a['bias']:4d} | en {en.get('median')}/{en.get('p90')} es {es.get('median')}/{es.get('p90')}")
    print("               " + "  ".join(per_song))
