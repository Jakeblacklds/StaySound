"""Where does the voice actually stop at line ends: Apple's end, ours, or neither?"""
import json, sys
import numpy as np, librosa
from common import DATA, SONGS, reference_words, lyric_words, matched, stats, vocals
HOP, SR = 80, 16000
apple_vs_off, ours_vs_off = [], []
for sid, song in SONGS.items():
    if song.get('referenceOffset') or not (DATA / 'refs' / f'{sid}.json').exists():
        continue
    y, _ = librosa.load(vocals(sid), sr=SR, mono=True)
    db = librosa.amplitude_to_db(librosa.feature.rms(y=y, frame_length=400, hop_length=HOP)[0], ref=np.max)
    data = json.loads((DATA / 'refs' / f'{sid}.json').read_text())['lyrics']
    exp = json.loads((DATA / 'runs/headp' / sid / 'exp.json').read_text())
    pairs = matched(reference_words(sid), lyric_words(exp))
    for (r, h), nxt in zip(pairs, pairs[1:] + [None]):
        i = r['line']
        if not (nxt is None or nxt[0]['line'] != i) or not data[i].get('syllabus') or i + 1 >= len(data):
            continue
        a_end = data[i]['syllabus'][-1]['time'] + data[i]['syllabus'][-1]['duration']
        if data[i + 1]['time'] - a_end < 400:
            continue
        f0 = int(r['start'] / 1000 * SR / HOP)
        f1 = int(data[i + 1]['time'] / 1000 * SR / HOP)
        level = np.median(db[f0:f0 + 20])
        off = None
        for f in range(f0 + 4, f1):
            if np.all(db[f:f + 30] < level - 20):  # 150 ms well below the word
                off = f * HOP / SR * 1000
                break
        if off is None:
            continue
        apple_vs_off.append(a_end - off)
        ours_vs_off.append(h['end'] - off)
print('Apple end - voice off:', stats(apple_vs_off))
print('Ours  end - voice off:', stats(ours_vs_off))
