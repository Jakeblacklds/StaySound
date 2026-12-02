"""Do spectral onsets on the vocal stem coincide with Apple word starts?

1. recall: share of reference word starts with a detected onset within ±50/±100 ms
2. snap: move each pipeline word start to the nearest onset within ±W ms
"""
import json, pathlib, sys
import numpy as np, librosa
sys.path.insert(0, str(pathlib.Path(__file__).parent))
from common import DATA, SONGS, lyric_words as hyp_words, matched as match, reference_words, stats, vocals

TAG = sys.argv[1] if len(sys.argv) > 1 else "head"
SR, HOP = 16000, 80  # 5 ms frames


def features(y):
    mel = librosa.feature.melspectrogram(y=y, sr=SR, n_fft=1024, hop_length=HOP, n_mels=64, fmin=60, fmax=7600)
    logmel = librosa.power_to_db(mel, ref=np.max)
    flux = np.maximum(0, np.diff(logmel, axis=1, prepend=logmel[:, :1])).mean(axis=0)
    # Consonants live above ~2.5 kHz; vowels below.
    hf = logmel[mel.shape[0] * 2 // 3:].mean(axis=0)
    hf_flux = np.maximum(0, np.diff(hf, prepend=hf[:1]))
    rms = librosa.feature.rms(y=y, frame_length=400, hop_length=HOP)[0]
    rms_db = librosa.amplitude_to_db(rms, ref=np.max)
    rms_flux = np.maximum(0, np.diff(rms_db, prepend=rms_db[:1]))
    n = min(len(flux), len(rms_flux))
    return {"flux": flux[:n], "hf": hf_flux[:n], "rms": rms_flux[:n],
            "combo": (flux[:n] / (flux.std() + 1e-9) + hf_flux[:n] / (hf_flux.std() + 1e-9))}


def peaks(curve, delta):
    smooth = np.convolve(curve, np.ones(3) / 3, mode="same")
    picked = librosa.util.peak_pick(smooth, pre_max=6, post_max=6, pre_avg=20, post_avg=20, delta=delta, wait=10)
    return picked * HOP / SR * 1000


results = {}
for key in SONGS:
    if not (DATA / "refs" / f"{key}.json").exists() or SONGS[key].get("referenceOffset"):
        continue
    y, _ = librosa.load(vocals(key), sr=SR, mono=True)
    feats = features(y)
    ref = reference_words(key)
    starts = np.array([w["start"] for w in ref])
    out = DATA / "runs" / TAG / key / "exp.json"
    pairs = match(ref, hyp_words(json.loads(out.read_text()))) if out.exists() else []
    for name, curve in feats.items():
        z = (curve - curve.mean()) / (curve.std() + 1e-9)
        for delta in (0.3, 0.6, 1.0):
            onsets = peaks(z, delta)
            if not len(onsets):
                continue
            nearest = np.abs(starts[:, None] - onsets[None, :]).min(axis=1)
            r = results.setdefault((name, delta), {"r50": [], "r100": [], "density": [], **{f"snap{w}": [] for w in (40, 60, 100)}})
            r["r50"] += list(nearest <= 50); r["r100"] += list(nearest <= 100)
            r["density"].append(len(onsets) / (len(y) / SR))
            for w in (40, 60, 100):
                for g, h in pairs:
                    d = onsets - h["start"]
                    close = d[np.abs(d) <= w]
                    s = h["start"] + close[np.argmin(np.abs(close))] if len(close) else h["start"]
                    r[f"snap{w}"].append(s - g["start"])
    base = [h["start"] - g["start"] for g, h in pairs]
    results.setdefault(("none", 0), {"snap0": []})["snap0"] += base

b = stats(results[("none", 0)]["snap0"])
if b:
    print(f"pipeline {TAG}: median {b['median']} p90 {b['p90']} <50 {b['<50']}% <100 {b['<100']}%")
for (name, delta), r in sorted(results.items()):
    if name == "none":
        continue
    line = f"{name:6s} δ{delta:<4} onsets/s {np.mean(r['density']):4.1f} recall50 {100*np.mean(r['r50']):4.0f}% recall100 {100*np.mean(r['r100']):4.0f}% |"
    for w in (40, 60, 100):
        s = stats(r[f"snap{w}"])
        if s:
            line += f" snap±{w}: {s['median']}/{s['p90']} <50 {s['<50']}%"
    print(line)
