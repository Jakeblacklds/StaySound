"""Recover a misplaced phrase only when unconstrained decoding locates its onset."""
from bisect import bisect_left
from itertools import groupby


def greedy_letters(scores, vocab, frame_ms):
    """Read Music-CTC without forcing it to consume the supplied lyrics."""
    symbols = {idx: char for char, idx in vocab.items() if len(char) == 1 and char != "|"}
    letters, times = [], []
    ids = scores.argmax(-1).tolist()
    for frame, idx in enumerate(ids):
        if frame and ids[frame-1] == idx:
            continue
        if idx in symbols:
            letters.append(symbols[idx])
            times.append(frame * frame_ms)
    return "".join(letters), times


def disputed_runs(music, sylla, line_ids, shift):
    # Require two consecutive early Sylla words, bounded on the right by agreement.
    gaps = [a - b + shift for (a, _), (b, _) in zip(music, sylla)]
    start = 0
    for early, group in groupby(gaps, lambda gap: gap > 450):
        stop = start + sum(1 for _ in group)
        left_ok = start == 0 or (line_ids[start-1] != line_ids[start] and abs(gaps[start-1]) <= 180)
        right_ok = stop < len(gaps) and abs(gaps[stop]) <= 180
        if early and left_ok and right_ok and 2 <= stop - start <= 32:
            yield start, stop
        start = stop


def locate_onset(text, times, tokens, music, first, stop, left, right):
    lo, hi = bisect_left(times, left), bisect_left(times, right)
    # Adjacent words can be joined in the raw singing transcript.
    prefix = "".join(tokens[first:min(stop, first + 5)])
    if len(prefix) >= 8:
        pos = text.find(prefix, lo, hi)
        if pos >= 0:
            if text.find(prefix, pos + 1, hi) >= 0:
                return None
            return times[pos]
    # A misheard first word can still have a distinct attack followed by a
    # clearly recognised second word. Avoid extrapolating across a long phrase.
    if stop - first != 2 or len(tokens[first+1]) < 4:
        return None
    a, b = music[first][0], music[first+1][0]
    if not (left <= a < b < right and b-a <= 1000):
        return None
    i, j = bisect_left(times, a), bisect_left(times, b)
    if (i < j < hi and times[i] == a and times[j] == b and
            text.startswith(tokens[first+1], j, hi) and
            (i == 0 or a-times[i-1] >= 400)):
        return a
    return None


def recover(scores, tokens, line_ids, vocab, edges, chars, *, decode, normalize, frame_ms, shift):
    """Re-decode only short disputed spans. Preserve text, order and reliable neighbours."""
    music, sylla = edges[True], edges[False]
    runs = list(disputed_runs(music, sylla, line_ids, shift))
    if not runs:
        return []
    text, times = greedy_letters(scores[True], vocab, frame_ms)
    words = [normalize(t) for t in tokens]
    recovered = []
    for first, stop in runs:
        left = max(music[first-1][1], sylla[first-1][1]) if first else 0
        right = music[stop][0]
        onset = locate_onset(text, times, words, music, first, stop, left, right)
        if onset is None or onset - sylla[first][0] < 600:
            continue
        begin = max(left, onset - 200)
        proposals, anchors = {}, {}
        for model in (True, False):
            segment = scores[model][begin//frame_ms:edges[model][stop][0]//frame_ms]
            cuts = []
            try:
                decoded = decode(segment, tokens[first:stop], vocab, model, cuts)
            except ValueError:
                break
            proposals[model] = [(a+begin, b+begin) for a, b in decoded]
            anchors[model] = [[v+begin for v in row] for row in cuts]
        if len(proposals) != 2:
            continue
        if abs(proposals[True][0][0] - onset) > 80:
            continue
        if any(abs(a + shift - b) > 180 for (a, _), (b, _) in
               zip(proposals[True], proposals[False])):
            continue
        # Preserve the 40 ms minimum between fused starts, including both seams.
        starts = [a+b for (a, _), (b, _) in zip(proposals[True], proposals[False])]
        if first:
            starts.insert(0, music[first-1][0] + sylla[first-1][0])
        starts.append(music[stop][0] + sylla[stop][0])
        if any(b-a < 80 for a, b in zip(starts, starts[1:])):
            continue
        for model in (True, False):
            edges[model][first:stop] = proposals[model]
            chars[model][first:stop] = anchors[model]
        recovered.append(first)
    return recovered
