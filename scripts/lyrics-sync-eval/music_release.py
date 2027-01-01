"""Experimental Music-CTC onsets with phrase releases from StaySound's vocal envelope."""
import argparse
import bisect
import json
import subprocess
import sys

from common import DATA, REPO
from jamendo import TRACKS, reference, stem
from jamendo_score import apply_onsets, load_edges


def recover_releases(edges, lines, offsets):
    """Follow adjacent words, stopping at a vocal break. Never advance the next onset."""
    last_words = set()
    cursor = 0
    for line in lines:
        cursor += len(line["text"].split())
        last_words.add(cursor - 1)
    if cursor != len(edges):
        raise ValueError("Incorrect word count")
    recovered = []
    for i, (start, peak_end) in enumerate(edges):
        following = edges[i + 1][0] if i + 1 < len(edges) else None
        limit = min(peak_end + 6000, following) if following is not None else peak_end + 6000
        # CTC often spikes early on a held final vowel. Look forward for the
        # first contiguous vocal release, bounded by the following onset.
        pos = bisect.bisect_left(offsets, max(start + 80, peak_end - 40))
        end = peak_end
        if pos < len(offsets) and offsets[pos] <= limit:
            end = round(offsets[pos])
        elif following is not None and following - peak_end <= (350 if i in last_words else 700):
            end = following
        recovered.append((start, end))
    return apply_onsets(recovered, [a for a, _ in edges])


def main():
    import numpy as np
    sys.path.insert(0, str(REPO / "src-tauri/python"))
    from refine_sustains import voice_offsets

    parser = argparse.ArgumentParser()
    parser.add_argument("--tag", default="jamendo-v1")
    args = parser.parse_args()
    for key, (name, _) in TRACKS.items():
        tokens, lines, _, _ = reference(name)
        folder = DATA / "runs" / args.tag / key
        edges = load_edges(folder, "music", tokens)
        raw = subprocess.check_output(["ffmpeg", "-v", "error", "-i", str(stem(name)),
                                       "-ac", "1", "-ar", "16000", "-f", "f32le", "-"])
        offsets = voice_offsets(np.frombuffer(raw, dtype="<f4"))
        result = recover_releases(edges, lines, offsets)
        (folder / "release.json").write_text(json.dumps(result))


if __name__ == "__main__":
    main()
