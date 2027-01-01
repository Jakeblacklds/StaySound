"""Line-final word end error, scored only before a reference pause >= 400 ms."""
import json, sys
from common import DATA, SONGS, reference_words, lyric_words, matched, stats

def end_errors(sid, lyrics):
    data = json.loads((DATA / 'refs' / f'{sid}.json').read_text())['lyrics']
    line_end = {i: l['syllabus'][-1]['time'] + l['syllabus'][-1]['duration'] for i, l in enumerate(data) if l.get('syllabus')}
    reference = reference_words(sid)
    last_word = {word['line']: word for word in reference}
    pairs = matched(reference, lyric_words(lyrics))
    out = []
    for r, h in pairs:
        i = r['line']
        if r is last_word[i] and i + 1 in line_end and data[i + 1]['time'] - line_end[i] >= 400:
            out.append(h['end'] - line_end[i])
    return out

if __name__ == '__main__':
    tag, stage = sys.argv[1], sys.argv[2] if len(sys.argv) > 2 else 'exp'
    pooled = []
    for sid, song in SONGS.items():
        path = DATA / 'runs' / tag / sid / f'{stage}.json'
        if song.get('referenceOffset') or not path.exists() or not (DATA / 'refs' / f'{sid}.json').exists():
            continue
        e = end_errors(sid, json.loads(path.read_text())); pooled += e
        s = stats(e)
        if s:
            print(f"  {sid:10s} n {s['n']} median {s['median']} p90 {s['p90']} bias {s['bias']}")
    print(tag, stage, stats(pooled))
