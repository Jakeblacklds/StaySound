"""python3 summarize.py TAG [TAG...] [--stage exp] -> pooled onset error per tag."""
import json
import sys

from common import DATA, SONGS, lyric_words, matched, reference_words, stats

args = sys.argv[1:]
stage = "exp"
if "--stage" in args:
    stage = args.pop(args.index("--stage") + 1); args.remove("--stage")
for tag in args:
    pooled = {"all": [], "en": [], "es": []}
    per_song = []
    total = 0
    for song_id, song in SONGS.items():
        if song.get("referenceOffset"):
            continue
        path = DATA / "runs" / tag / song_id / f"{stage}.json"
        if not path.exists() or not (DATA / "refs" / f"{song_id}.json").exists():
            continue
        reference = reference_words(song_id)
        total += len(reference)
        pairs = matched(reference, lyric_words(json.loads(path.read_text())))
        errors = [h["start"] - r["start"] for r, h in pairs]
        if not errors:
            print(f"{tag} {song_id}: no matched words")
            continue
        pooled["all"] += errors
        pooled[song["lang"]] += errors
        s = stats(errors)
        per_song.append(f"{song_id}:{s['median']}/{s['p90']}")
    a, en, es = (stats(pooled[k]) for k in ("all", "en", "es"))
    if not a:
        continue
    print(f"{tag:14s} {stage:7s} matched {a['n']}/{total}  median {a['median']:3d}  p90 {a['p90']:4d}  "
          f"p95 {a['p95']:4d}  >=500 {a['>=500']}  <50 {a['<50']:2d}%  "
          f"<100 {a['<100']:2d}%  bias {a['bias']:4d} | en {en.get('median')}/{en.get('p90')} es {es.get('median')}/{es.get('p90')}")
    print("               " + "  ".join(per_song))
