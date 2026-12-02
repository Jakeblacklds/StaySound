"""Grid-search refine_sustains thresholds against Apple line-final word ends.

pYIN is computed once per song and cached; the extension rule is re-run for
every parameter set. Scores line-final ends before a >= 400 ms reference
pause (ends.py) on the pipeline output of a tag, before pYIN ran.
"""
import copy, importlib.util, itertools, json, pathlib, sys
import numpy as np
from common import DATA, REPO, SONGS, stats, vocals
from ends import end_errors

spec = importlib.util.spec_from_file_location("refine", REPO / "src-tauri/python/refine_sustains.py")
refine = importlib.util.module_from_spec(spec)
spec.loader.exec_module(refine)
import librosa

TAG = sys.argv[1] if len(sys.argv) > 1 else "head"
CACHE = DATA / "pyin"
CACHE.mkdir(exist_ok=True)


def features(sid):
    path = CACHE / f"{sid}.npz"
    if path.exists():
        z = np.load(path)
        return z["rms_db"], z["f0"], z["voiced"], z["prob"]
    audio, _ = librosa.load(vocals(sid), sr=refine.TARGET_SR, mono=True)
    rms = librosa.feature.rms(y=audio, frame_length=refine.FRAME_LENGTH, hop_length=refine.HOP_LENGTH, center=True)[0]
    rms_db = librosa.amplitude_to_db(rms, ref=np.max)
    f0, voiced, prob = librosa.pyin(audio, fmin=librosa.note_to_hz("C2"), fmax=librosa.note_to_hz("C7"),
                                    sr=refine.TARGET_SR, frame_length=refine.FRAME_LENGTH,
                                    hop_length=refine.HOP_LENGTH, fill_na=np.nan)
    n = min(len(rms_db), len(f0), len(prob))
    np.savez(path, rms_db=rms_db[:n], f0=f0[:n], voiced=np.asarray(voiced[:n], bool), prob=np.nan_to_num(prob[:n]))
    return features(sid)


def extend(lyrics, feats, voiced_min, drop_db, gap_frames, min_ext, conf_min, tail_ms):
    rms_db, f0, voiced, prob = feats
    n = len(rms_db)
    finite = np.isfinite(f0) & (f0 > 0)
    lyrics = copy.deepcopy(lyrics)
    onsets = sorted(int(w["startMs"]) for l in lyrics["lines"] for w in l["words"])
    to_frame = lambda ms: max(0, min(n - 1, round(ms * refine.TARGET_SR / 1000 / refine.HOP_LENGTH)))
    to_ms = lambda f: round(f * refine.HOP_LENGTH * 1000 / refine.TARGET_SR)
    for line in lyrics["lines"]:
        words = line["words"]
        for k, word in enumerate(words):
            if float(word.get("confidence", 0) or 0) <= 0.15:
                continue
            syl_start = int((word.get("syllables") or [word])[-1]["startMs"])
            end = int(word["endMs"])
            if k + 1 < len(words):
                limit = int(words[k + 1]["startMs"]) - 30
            else:
                following = next((o for o in onsets if o > int(word["startMs"])), None)
                limit = min(to_ms(n - 1), end + refine.MAX_EXTENSION_MS)
                limit = min(limit, following - 30) if following else limit
            limit = max(end, limit)
            s, b, lf = to_frame(syl_start), to_frame(end), to_frame(limit)
            a0 = max(s, b - 80)
            sl = slice(a0, min(n, b + 11))
            anchor = prob[sl] >= voiced_min
            ref = float(np.median(rms_db[sl][anchor])) if np.any(anchor) else float(np.percentile(rms_db[sl], 70))
            active = (prob >= voiced_min) & (rms_db >= max(-60.0, ref - drop_db)) & (finite | voiced)
            seeds = np.flatnonzero(active[a0:b + 1]) + a0
            if len(seeds) < 3:
                continue
            last, gap = int(seeds[-1]), 0
            for f in range(int(seeds[-1]) + 1, lf + 1):
                if active[f]:
                    last, gap = f, 0
                else:
                    gap += 1
                    if gap > gap_frames:
                        break
            acoustic_end = min(limit, to_ms(last + 1) + tail_ms)
            region = slice(max(s, int(seeds[0])), last + 1)
            ratio = float(np.mean(active[region]))
            probs = prob[region][active[region]]
            conf = 0.5 * (float(np.median(probs)) if len(probs) else 0) + 0.32 * ratio + 0.18 * min(1, max(0, (acoustic_end - syl_start) / 1500))
            if acoustic_end - end >= min_ext and conf >= conf_min:
                word["endMs"] = acoustic_end
    return lyrics


songs = [sid for sid, s in SONGS.items() if not s.get("referenceOffset") and (DATA / "refs" / f"{sid}.json").exists()]
inputs = {sid: json.loads((DATA / "runs" / TAG / sid / "exp.json").read_text()) for sid in songs}
feats = {sid: features(sid) for sid in songs}
base = []
for sid in songs:
    base += end_errors(sid, inputs[sid])
print("no refinement", stats(base))
grid = itertools.product([0.3, 0.15, 0.05], [20, 26, 32], [14, 25], [120, 60], [0.52, 0.35], [35, 90])
rows = []
for params in grid:
    errors = []
    for sid in songs:
        errors += end_errors(sid, extend(inputs[sid], feats[sid], *params))
    s = stats(errors)
    rows.append((s["median"] + 0.5 * s["p90"], params, s))
current = next(r for r in rows if r[1] == (0.3, 20, 14, 120, 0.52, 35))
print("current rule ", current[2])
for score, params, s in sorted(rows)[:10]:
    print("voiced %.2f drop %d gap %d minext %d conf %.2f tail %d ->" % params, s)
