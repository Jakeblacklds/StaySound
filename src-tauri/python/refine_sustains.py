"""Refine sung-vowel offsets using the separated vocal signal.

The forced aligner remains authoritative for phoneme/word onsets.  This pass is
deliberately asymmetric: it may extend the final syllable of a word when pitch
and vocal energy prove that the singer is still sustaining it, but it never
moves a trusted onset and never guesses through an acoustic gap.
"""

import bisect
import json
import math
import re
import sys

import librosa
import numpy as np
from scipy.signal import medfilt


TARGET_SR = 8_000
HOP_LENGTH = 80  # 10 ms
FRAME_LENGTH = 512  # 64 ms: stable enough for low sung fundamentals
MAX_EXTENSION_MS = 6000
MAX_UNVOICED_GAP_FRAMES = 14  # bridge vibrato/aspiration, not a real breath
MIN_EXTENSION_MS = 120
MIN_SUSTAIN_MS = 850
MIN_NOTE_MS = 80
MIN_ANCHOR_MS = 400
# A line-initial word the aligner stretched over the previous held note.
CLAIM_MIN_SPAN_MS = 400
CLAIM_MAX_GAP_MS = 300
CLAIM_KEEP_MS = 250
CLAIM_PITCH_STEP = 1.0  # semitones: the next word arrives on a new note
CLAIM_PITCH_FRAMES = 5

# Voice-offs: where the voice falls well below its own level and stays there.
# Same rule and numbers as the timing editor (web/src/karaoke/vocalBoundaries.ts),
# so the marks the editor shows are the ones line ends were snapped to.
OFFSET_SR = 16_000
OFFSET_FRAME = 512
OFFSET_HOP = 160
OFFSET_RANGE_DB = 48
OFFSET_SILENT_BELOW = 0.3
OFFSET_DROP_DB = 18
OFFSET_HOLD_FRAMES = 15
SNAP_EXTEND_MS = 700
SNAP_SHORTEN_MS = 250

# A line's first word pinned to where the previous line stopped.
SETTLE_SYLLABLE_MS = 250
SETTLE_MIN_MS = 200
SETTLE_MAX_MS = 700
SETTLE_DETACHED_MS = 300
SETTLE_STRETCHED_MS = 800
SETTLE_PINNED_MS = 150


def ms_to_frame(milliseconds, frame_count):
    return max(0, min(frame_count - 1, round(milliseconds * TARGET_SR / 1000 / HOP_LENGTH)))


def frame_to_ms(frame):
    return round(frame * HOP_LENGTH * 1000 / TARGET_SR)


def clamp(value, low, high):
    return max(low, min(high, value))


def connected_voiced_end(active, seed, limit):
    """Walk forward while activity is continuous, tolerating tiny pitch gaps."""
    last_active = seed
    gap = 0
    for frame in range(seed + 1, limit + 1):
        if active[frame]:
            last_active = frame
            gap = 0
        else:
            gap += 1
            if gap > MAX_UNVOICED_GAP_FRAMES:
                break
    return last_active


def merge_short_note_runs(runs):
    if len(runs) < 2:
        return runs
    changed = True
    while changed and len(runs) > 1:
        changed = False
        for index, run in enumerate(runs):
            if frame_to_ms(run[1] - run[0] + 1) >= MIN_NOTE_MS:
                continue
            if index == 0:
                target = 1
            elif index == len(runs) - 1:
                target = index - 1
            else:
                left_distance = abs(run[2] - runs[index - 1][2])
                right_distance = abs(run[2] - runs[index + 1][2])
                target = index - 1 if left_distance <= right_distance else index + 1
            if target < index:
                runs[target][1] = run[1]
            else:
                runs[target][0] = run[0]
            runs.pop(index)
            changed = True
            break
    return runs


def note_events(start_frame, end_frame, active, midi, voiced_probability, syllable_start, syllable_end):
    pitched = np.isfinite(midi) & active
    indices = np.flatnonzero(pitched[start_frame : end_frame + 1]) + start_frame
    if not len(indices):
        return []

    finite_indices = np.flatnonzero(np.isfinite(midi))
    if not len(finite_indices):
        return []
    interpolated = np.interp(np.arange(len(midi)), finite_indices, midi[finite_indices])
    smoothed = medfilt(interpolated, kernel_size=7)
    runs = []
    run_start = int(indices[0])
    previous = int(indices[0])
    pitches = [float(smoothed[previous])]
    for raw_index in indices[1:]:
        frame = int(raw_index)
        pitch = float(smoothed[frame])
        current_pitch = float(np.median(pitches[-9:]))
        has_gap = frame - previous > MAX_UNVOICED_GAP_FRAMES
        has_stable_change = abs(pitch - current_pitch) >= 0.8
        if has_gap or has_stable_change:
            runs.append([run_start, previous, float(np.median(pitches))])
            run_start = frame
            pitches = []
        pitches.append(pitch)
        previous = frame
    runs.append([run_start, previous, float(np.median(pitches))])
    runs = merge_short_note_runs(runs)

    notes = []
    for first, last, pitch in runs:
        begin = max(syllable_start, frame_to_ms(first))
        end = min(syllable_end, frame_to_ms(last + 1))
        if end - begin < MIN_NOTE_MS:
            continue
        probability = float(np.median(voiced_probability[first : last + 1]))
        notes.append(
            {
                "startMs": begin,
                "endMs": end,
                "pitchMidi": round(pitch, 2),
                "confidence": round(clamp(probability, 0.0, 1.0), 3),
            }
        )
    return notes


def held_note_end(smoothed_midi, active, seed, protected_last, end_frame):
    """Last frame of the note held from seed, once past protected_last.

    Beyond the aligner's own limit, voice alone does not prove the old word
    is still sounding: legato runs straight into the next word. A stable
    move away from the held pitch does, so stop there.
    """
    held = smoothed_midi[max(0, seed - 20) : protected_last + 1][active[max(0, seed - 20) : protected_last + 1]]
    held = held[np.isfinite(held)]
    if not len(held) or end_frame <= protected_last:
        return min(end_frame, protected_last) if end_frame > protected_last else end_frame
    pitch = float(np.median(held))
    run = 0
    for frame in range(protected_last + 1, end_frame + 1):
        away = not np.isfinite(smoothed_midi[frame]) or abs(smoothed_midi[frame] - pitch) >= CLAIM_PITCH_STEP
        run = run + 1 if away else 0
        if run >= CLAIM_PITCH_FRAMES:
            return max(protected_last, frame - run)
    return end_frame


def claim_from_following(word, start_ms):
    """Start `word` later at start_ms, dropping the syllables it no longer covers."""
    word["startMs"] = start_ms
    syllables = [syllable for syllable in word.get("syllables") or [] if int(syllable["endMs"]) > start_ms + 30]
    if syllables:
        syllables[0]["startMs"] = max(int(syllables[0]["startMs"]), start_ms)
    word["syllables"] = syllables


def voice_offsets(samples, sample_rate=OFFSET_SR):
    """Times (ms) where a stretch of voice dies away, ascending."""
    frame, hop = OFFSET_FRAME, OFFSET_HOP
    count = max(0, (len(samples) - frame) // hop + 1)
    if not count:
        return []
    windows = np.arange(frame)[None, :] + hop * np.arange(count)[:, None]
    energy = np.sum(np.asarray(samples, dtype=np.float64)[windows] ** 2, axis=1)
    loudness = 10 * np.log10(energy / frame + 1e-12)
    ceiling = np.sort(loudness)[int(len(loudness) * 0.995)]
    level = np.clip((loudness - (ceiling - OFFSET_RANGE_DB)) / OFFSET_RANGE_DB, 0, 1)
    offsets, peak, quiet, last_voiced = [], -np.inf, 0, -1
    for index in range(count):
        if level[index] >= OFFSET_SILENT_BELOW and loudness[index] > peak - OFFSET_DROP_DB:
            peak = loudness[index] if last_voiced < 0 else max(peak, loudness[index])
            last_voiced, quiet = index, 0
        elif last_voiced >= 0:
            quiet += 1
            if quiet >= OFFSET_HOLD_FRAMES:
                centre = last_voiced * hop + frame / 2
                offsets.append(centre / sample_rate * 1000 + hop / sample_rate * 500)
                last_voiced, peak = -1, -np.inf
    return offsets


def snap_line_ends(lyrics, offsets):
    """Move each line's last word end to a nearby voice-off.

    The aligner and pYIN both stop a little early or late on a line's final
    vowel; where the voice actually dies away is clearer than either. Ends
    may grow further than they shrink: a held note fading out reads as voice
    for longer than the word was recognised, rarely the reverse.
    """
    if not offsets:
        return
    lines = lyrics.get("lines", [])
    for line_index, line in enumerate(lines):
        words = line.get("words") or []
        if not words:
            continue
        word = words[-1]
        end = int(word["endMs"])
        next_start = next((int(other["words"][0]["startMs"]) for other in lines[line_index + 1 :] if other.get("words")), None)
        position = bisect.bisect_left(offsets, end)
        candidates = [
            offset
            for offset in offsets[max(0, position - 1) : position + 1]
            if (end < offset <= end + SNAP_EXTEND_MS or end - SNAP_SHORTEN_MS <= offset <= end)
            and offset > int(word["startMs"]) + 80
            and (next_start is None or offset < next_start - 30)
        ]
        if not candidates:
            continue
        snapped = round(min(candidates, key=lambda offset: abs(offset - end)))
        syllables = word.get("syllables") or []
        if syllables and snapped <= int(syllables[-1]["startMs"]) + 40:
            continue
        word["endMs"] = snapped
        if syllables:
            syllables[-1]["endMs"] = snapped
            notes = [note for note in syllables[-1].get("notes") or [] if note["startMs"] < snapped - 40]
            for note in notes:
                note["endMs"] = min(note["endMs"], snapped)
            if "notes" in syllables[-1]:
                syllables[-1]["notes"] = notes
        line["endMs"] = max(snapped, max(int(other["endMs"]) for other in words))


def syllable_count(word):
    if word.get("syllables"):
        return len(word["syllables"])
    return max(1, len(re.findall(r"[aeiouyáéíóúü]+", str(word.get("text", "")).lower())))


def settle_line_starts(lyrics):
    """Move a line's first word up to the second when it was left at the previous line's end.

    Synced-lyric providers often give lines back to back, so the window every
    aligner (and Whisper) sees starts where the last line stopped, and the
    first word stays pinned there while the rest of the line is sung a second
    later. Pinned, then either cut off from the next word or stretched far
    past what its syllables need, it belongs just before the next word.
    """
    previous_end = None
    for line in lyrics.get("lines", []):
        words = line.get("words") or []
        if len(words) >= 2 and previous_end is not None:
            first, second = words[0], words[1]
            start, end, following = int(first["startMs"]), int(first["endMs"]), int(second["startMs"])
            expected = clamp(SETTLE_SYLLABLE_MS * syllable_count(first), SETTLE_MIN_MS, SETTLE_MAX_MS)
            pinned = start - previous_end < SETTLE_PINNED_MS
            detached = following - end > SETTLE_DETACHED_MS
            stretched = end - start > max(SETTLE_STRETCHED_MS, 2.5 * expected)
            settled = max(start, following - expected)
            if pinned and (detached or stretched) and settled > start + 40:
                span = max(1, end - start)
                for syllable in first.get("syllables") or []:
                    place = lambda ms: round(settled + (min(int(ms), end) - start) * (following - settled) / span)
                    syllable["startMs"], syllable["endMs"] = place(syllable["startMs"]), place(syllable["endMs"])
                first["startMs"], first["endMs"] = settled, following
                line["startMs"] = settled
        if words:
            previous_end = int(words[-1]["endMs"])


def next_onset_after(sorted_onsets, word_start):
    position = bisect.bisect_right(sorted_onsets, word_start)
    return sorted_onsets[position] if position < len(sorted_onsets) else None


def analyse(vocals_path):
    """Loudness and pitch tracks and voice-offs of the vocal stem, or None when it is silent."""
    wide, _ = librosa.load(vocals_path, sr=OFFSET_SR, mono=True)
    if not len(wide):
        raise RuntimeError("the separated vocal track is empty")
    if float(np.max(np.abs(wide))) < 1e-6:
        return None
    offsets = voice_offsets(wide)
    audio = librosa.resample(wide, orig_sr=OFFSET_SR, target_sr=TARGET_SR)
    rms = librosa.feature.rms(
        y=audio,
        frame_length=FRAME_LENGTH,
        hop_length=HOP_LENGTH,
        center=True,
    )[0]
    rms_db = librosa.amplitude_to_db(rms, ref=np.max)
    f0, voiced, voiced_probability = librosa.pyin(
        audio,
        fmin=librosa.note_to_hz("C2"),
        fmax=librosa.note_to_hz("C7"),
        sr=TARGET_SR,
        frame_length=FRAME_LENGTH,
        hop_length=HOP_LENGTH,
        fill_na=np.nan,
    )
    frame_count = min(len(rms_db), len(f0), len(voiced_probability))
    return (
        rms_db[:frame_count],
        f0[:frame_count],
        np.asarray(voiced[:frame_count], dtype=bool),
        np.nan_to_num(voiced_probability[:frame_count], nan=0.0),
        offsets,
    )


def refine(lyrics, rms_db, f0, voiced, voiced_probability, offsets=()):
    """Extend held final syllables in place from the vocal tracks, then settle line ends on voice-offs."""
    settle_line_starts(lyrics)
    frame_count = len(rms_db)
    midi = np.full(frame_count, np.nan)
    finite_pitch = np.isfinite(f0) & (f0 > 0)
    midi[finite_pitch] = librosa.hz_to_midi(f0[finite_pitch])

    words = [
        word
        for line in lyrics.get("lines", [])
        for word in line.get("words", [])
        if word.get("endMs", 0) > word.get("startMs", 0)
    ]
    all_onsets = sorted(int(word["startMs"]) for word in words)
    by_start = sorted(words, key=lambda word: int(word["startMs"]))
    smoothed_midi = np.full(frame_count, np.nan)
    if np.any(finite_pitch):
        finite_indices = np.flatnonzero(finite_pitch)
        smoothed_midi = medfilt(np.interp(np.arange(frame_count), finite_indices, midi[finite_indices]), kernel_size=7)
        smoothed_midi[~(finite_pitch | voiced)] = np.nan
    audio_end_ms = frame_to_ms(frame_count - 1)

    for line in lyrics.get("lines", []):
        line_words = line.get("words") or []
        for word_index, word in enumerate(line_words):
            # An interpolated text slot has no established acoustic identity.
            # Pitch activity alone cannot establish which missing word was sung.
            if float(word.get("confidence", 0) or 0) <= 0.15:
                continue
            syllables = word.get("syllables") or []
            if not syllables:
                # A word an aligner re-timed loses its syllables until phones
                # agree with it again; it can still hold a note. Measure it as
                # one syllable rather than leave its sustain unmeasured.
                syllables = [{"text": word.get("text", ""), "startMs": int(word["startMs"]),
                              "endMs": int(word["endMs"]), "phones": []}]
                word["syllables"] = syllables
            syllable = syllables[-1]
            syllable_start = int(syllable.get("startMs", word.get("startMs", 0)))
            baseline_end = int(word.get("endMs", syllable.get("endMs", syllable_start + 1)))
            if baseline_end <= syllable_start:
                continue

            following = None
            if word_index + 1 < len(line_words):
                hard_limit = int(line_words[word_index + 1].get("startMs", baseline_end)) - 30
            else:
                following_onset = next_onset_after(all_onsets, int(word["startMs"]))
                search_limit = min(audio_end_ms, baseline_end + MAX_EXTENSION_MS)
                hard_limit = min(search_limit, following_onset - 30) if following_onset else search_limit
                following = next((other for other in by_start if int(other["startMs"]) > int(word["startMs"]) and other is not word), None)
                # Forced alignment often starts the next line right where this
                # word stops being recognised and stretches it over the rest of
                # the held note. Let the note reclaim that time, keeping enough
                # of the next word for it to still be sung.
                if (
                    following is not None
                    and int(following["endMs"]) - int(following["startMs"]) >= CLAIM_MIN_SPAN_MS
                    and int(following["startMs"]) - baseline_end <= CLAIM_MAX_GAP_MS
                ):
                    hard_limit = min(search_limit, int(following["endMs"]) - CLAIM_KEEP_MS)
                else:
                    following = None
            protected_limit = max(baseline_end, min(hard_limit, int(following["startMs"]) - 30) if following else hard_limit)
            hard_limit = max(baseline_end, hard_limit)

            start_frame = ms_to_frame(syllable_start, frame_count)
            baseline_frame = ms_to_frame(baseline_end, frame_count)
            limit_frame = ms_to_frame(hard_limit, frame_count)
            anchor_first = max(start_frame, baseline_frame - 80)  # inspect up to 800 ms back
            # Qwen can hand a held word a single 80 ms frame, all consonant;
            # its vowel only gets a stable pitch after that. Look for the note
            # over the syllable's first MIN_ANCHOR_MS, never past the next word.
            anchor_last = min(limit_frame, max(baseline_frame, ms_to_frame(syllable_start + MIN_ANCHOR_MS, frame_count)))
            anchor_slice = slice(anchor_first, min(frame_count, anchor_last + 11))
            anchor_voiced = voiced_probability[anchor_slice] >= 0.30
            anchor_energy = rms_db[anchor_slice]
            if np.any(anchor_voiced):
                reference_db = float(np.median(anchor_energy[anchor_voiced]))
            else:
                reference_db = float(np.percentile(anchor_energy, 70)) if len(anchor_energy) else -80.0
            energy_threshold = max(-52.0, reference_db - 20.0)
            active = (
                (voiced_probability >= 0.30)
                & (rms_db >= energy_threshold)
                & (finite_pitch | voiced)
            )

            seed_candidates = np.flatnonzero(active[anchor_first : anchor_last + 1]) + anchor_first
            if len(seed_candidates) < 3:
                syllable["sustained"] = False
                syllable["timingConfidence"] = 0.0
                syllable["notes"] = []
                continue
            seed = int(seed_candidates[-1])
            acoustic_end_frame = connected_voiced_end(active, seed, limit_frame)
            if following is not None:
                acoustic_end_frame = held_note_end(
                    smoothed_midi, active, seed, ms_to_frame(protected_limit, frame_count), acoustic_end_frame
                )
            acoustic_end = min(hard_limit, frame_to_ms(acoustic_end_frame + 1) + 35)
            region_start = max(start_frame, seed_candidates[0])
            region = slice(region_start, acoustic_end_frame + 1)
            active_region = active[region]
            active_ratio = float(np.mean(active_region)) if len(active_region) else 0.0
            active_probabilities = voiced_probability[region][active_region]
            median_probability = float(np.median(active_probabilities)) if len(active_probabilities) else 0.0
            duration_score = min(1.0, max(0.0, (acoustic_end - syllable_start) / 1_500))
            confidence = clamp(
                0.50 * median_probability + 0.32 * active_ratio + 0.18 * duration_score,
                0.0,
                1.0,
            )
            extension = acoustic_end - baseline_end
            refined_end = baseline_end
            if extension >= MIN_EXTENSION_MS and confidence >= 0.52:
                refined_end = acoustic_end
                word["endMs"] = refined_end
                syllable["endMs"] = refined_end
                line["endMs"] = max(int(line.get("endMs", refined_end)), refined_end)
                if following is not None and refined_end > int(following["startMs"]) - 30:
                    claim_from_following(following, refined_end + 30)

            total_duration = refined_end - syllable_start
            syllable["sustained"] = total_duration >= MIN_SUSTAIN_MS and confidence >= 0.45
            syllable["timingConfidence"] = round(confidence, 3)
            has_useful_note_evidence = syllable["sustained"] or refined_end > baseline_end
            syllable["notes"] = (
                note_events(
                    start_frame,
                    ms_to_frame(refined_end, frame_count),
                    active,
                    midi,
                    voiced_probability,
                    syllable_start,
                    refined_end,
                )
                if has_useful_note_evidence
                else []
            )

    snap_line_ends(lyrics, list(offsets))


def main(vocals_path, lyrics_path):
    with open(lyrics_path, encoding="utf-8") as handle:
        lyrics = json.load(handle)
    bilingual = "bilingual" in str(lyrics.get("alignment", ""))
    phoneme_alignment = "mfa-bilingual-phoneme-v3" if bilingual else "mfa-phoneme-v3"
    acoustic_alignment = (
        "mfa-bilingual-phoneme+acoustic-v4" if bilingual else "mfa-phoneme+acoustic-v4"
    )
    if str(lyrics.get("alignment", "")).startswith("qwen3-sofa-"):
        phoneme_alignment = lyrics["alignment"]
        acoustic_alignment = lyrics["alignment"].replace("qwen3-sofa-", "qwen3-sofa+acoustic-", 1)

    tracks = analyse(vocals_path)
    if tracks is None:
        lyrics["alignment"] = phoneme_alignment
        with open(lyrics_path, "w", encoding="utf-8") as handle:
            json.dump(lyrics, handle, ensure_ascii=False)
        return
    refine(lyrics, *tracks)
    lyrics["alignment"] = acoustic_alignment
    lyrics["acousticModel"] = "librosa-pyin-v1"
    with open(lyrics_path, "w", encoding="utf-8") as handle:
        json.dump(lyrics, handle, ensure_ascii=False)


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
