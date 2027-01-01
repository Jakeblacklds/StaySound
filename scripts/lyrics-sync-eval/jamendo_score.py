"""Paired, full-coverage scoring of the public lyrics pilot, in milliseconds."""
import argparse
import json
import math

from common import DATA, stats
from jamendo import TRACKS, reference

CALIBRATION = ("hila", "palabras")
TEST = tuple(key for key in TRACKS if key not in CALIBRATION)


def load_edges(directory, stage, tokens):
    data = json.loads((directory / f"{stage}.json").read_text())
    if isinstance(data, dict):
        words = [w for line in data["lines"] for w in line["words"]]
        if [w["text"] for w in words] != tokens:
            raise ValueError(f"{directory.name}/{stage}: changed word sequence")
        data = [[w["startMs"], w["endMs"]] for w in words]
    # Whisper can emit a zero-duration token in the intermediate draft.
    # It still has an onset. Report the defect without dropping its error.
    collapsed = sum(a == b for a, b in data)
    if collapsed and stage == "retimed":
        print(f"{directory.name}: {collapsed} zero-duration draft words")
    if (len(data) != len(tokens) or (collapsed and stage != "retimed")
            or any(not (0 <= a <= b and math.isfinite(b)) for a, b in data)):
        raise ValueError(f"{directory.name}/{stage}: missing or invalid word spans")
    return data


def apply_onsets(edges, onsets):
    """Keep measured releases where possible, allowing at least 40 ms per word."""
    starts = [max(0, onset) for onset in onsets]
    if len(edges) != len(starts) or any(b - a < 40 for a, b in zip(starts, starts[1:])):
        raise ValueError("Invalid onset sequence")
    result = []
    for i, (start, (_, end)) in enumerate(zip(starts, edges)):
        end = max(start + 40, end)
        if i + 1 < len(starts):
            end = min(end, starts[i + 1])
        result.append((start, end))
    return result


def errors(edges, starts, ends):
    onsets = [a - t for (a, _), t in zip(edges, starts)]
    releases = [edges[i][1] - end for i, end in ends.items()]
    return onsets, releases


# Frozen on HILA and Palabras, nearest 20 ms frame. Never estimate per test song.
CORRECTION = {"mix": 80, "vocals": 80, "music": -40}


def candidate(directory, stage, tokens, calibrated):
    if stage in ("fusion", "hybrid"):
        mix = load_edges(directory, "mix", tokens)
        music = load_edges(directory, "music", tokens)
        if stage == "hybrid":
            return apply_onsets(mix, [a for a, _ in music])
        # Average onsets only. Music-CTC emits short spikes even on sustained words.
        starts = [round((a + CORRECTION["mix"] + b + CORRECTION["music"]) / 2)
                  for (a, _), (b, _) in zip(mix, music)]
        return apply_onsets(mix, starts)
    edges = load_edges(directory, stage, tokens)
    if calibrated and stage in CORRECTION:
        return apply_onsets(edges, [a + CORRECTION[stage] for a, _ in edges])
    return edges


def report(tag, songs, stage, calibrated):
    shift = CORRECTION.get(stage, 0) if calibrated else 0
    total, finals = [], []
    flagged = []
    for key in songs:
        name, lang = TRACKS[key]
        tokens, _, starts, ends = reference(name)
        edges = candidate(DATA / "runs" / tag / key, stage, tokens, calibrated)
        onset, release = errors(edges, starts, ends)
        if stage == "integrated":
            result = json.loads((DATA / "runs" / tag / key / "integrated.json").read_text())
            words = [word for line in result["lines"] for word in line["words"]]
            flagged.extend(error for error, word in zip(onset, words) if word.get("timingReview"))
        if stage == "hybrid":
            sylla = candidate(DATA / "runs" / tag / key, "mix", tokens, True)
            flagged.extend(err for err, (a, _), (b, _) in zip(onset, edges, sylla) if abs(a - b) > 150)
        total.extend(onset)
        finals.extend(release)
        print(f"{stage} {shift:+} {key} {lang}", stats(onset), "ends", stats(release))
    if stage in ("hybrid", "integrated"):
        print(f"Review {len(flagged)}/{len(total)} words, including {sum(abs(e) >= 500 for e in flagged)} errors >=500 ms")
    within = 100 * sum(abs(e) < 100 for e in total) / len(total)
    print(f"{stage} {shift:+} pooled", stats(total), f"under 100 ms {within:.2f}%", "ends", stats(finals))


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("stages", nargs="+", choices=["retimed", "mfa", "exp", "mix", "vocals", "music", "fusion", "hybrid", "release", "integrated"])
    parser.add_argument("--tag", default="jamendo-v1")
    parser.add_argument("--songs", nargs="+", choices=TRACKS, default=TEST)
    parser.add_argument("--calibrated", action="store_true", help="use fixed CTC onset corrections")
    args = parser.parse_args()
    for stage in args.stages:
        report(args.tag, args.songs, stage, args.calibrated)
