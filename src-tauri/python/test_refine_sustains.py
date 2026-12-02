import json
import tempfile
import unittest
from pathlib import Path

import numpy as np
import soundfile as sf

import refine_sustains


class RefineSustainsTests(unittest.TestCase):
    def test_next_onset_keeps_nearby_and_overlapping_following_lines(self):
        # A word ending at 1000 ms must not extend through a new line at
        # 1020 ms (previously skipped by the +40 ms lookup tolerance).
        self.assertEqual(refine_sustains.next_onset_after([100, 1020, 2500], 100), 1020)
        self.assertEqual(refine_sustains.next_onset_after([100, 900, 2500], 100), 900)
        self.assertIsNone(refine_sustains.next_onset_after([100], 100))

    def test_extends_a_connected_sung_vowel_but_stops_at_silence(self):
        sample_rate = refine_sustains.TARGET_SR
        time = np.arange(round(sample_rate * 2.2)) / sample_rate
        envelope = np.zeros_like(time)
        envelope[(time >= 0.1) & (time < 1.55)] = 0.28
        audio = np.sin(2 * np.pi * 220 * time) * envelope
        lyrics = {
            "language": "es",
            "model": "fixture",
            "lines": [
                {
                    "text": "va",
                    "startMs": 100,
                    "endMs": 800,
                    "words": [
                        {
                            "text": "va",
                            "startMs": 100,
                            "endMs": 800,
                            "confidence": 1,
                            "syllables": [
                                {
                                    "text": "va",
                                    "startMs": 100,
                                    "endMs": 800,
                                    "phones": ["b", "a"],
                                }
                            ],
                        }
                    ],
                }
            ],
        }

        with tempfile.TemporaryDirectory() as folder:
            audio_path = Path(folder) / "vocals.wav"
            lyrics_path = Path(folder) / "lyrics.json"
            sf.write(audio_path, audio, sample_rate)
            lyrics_path.write_text(json.dumps(lyrics), encoding="utf-8")
            refine_sustains.main(str(audio_path), str(lyrics_path))
            refined = json.loads(lyrics_path.read_text(encoding="utf-8"))

        word = refined["lines"][0]["words"][0]
        syllable = word["syllables"][0]
        self.assertGreaterEqual(word["endMs"], 1_450)
        self.assertLessEqual(word["endMs"], 1_700)
        self.assertTrue(syllable["sustained"])
        self.assertGreater(syllable["timingConfidence"], 0.5)
        self.assertTrue(syllable["notes"])
        self.assertTrue(all(note["endMs"] <= word["endMs"] for note in syllable["notes"]))

    def test_voice_offsets_mark_where_a_note_dies_away(self):
        sample_rate = refine_sustains.OFFSET_SR
        time = np.arange(int(sample_rate * 3.0)) / sample_rate
        audio = 0.3 * np.sin(2 * np.pi * 220 * time)
        audio[time >= 1.2] = 0.0
        offsets = refine_sustains.voice_offsets(audio)
        self.assertEqual(len(offsets), 1)
        self.assertAlmostEqual(offsets[0], 1_200, delta=30)

    def test_line_end_snaps_to_a_nearby_voice_off(self):
        def lyrics(end):
            return {"lines": [
                {"startMs": 0, "endMs": end, "words": [
                    {"text": "home", "startMs": 400, "endMs": end,
                     "syllables": [{"text": "home", "startMs": 400, "endMs": end, "notes": []}]}]},
                {"startMs": 3_000, "endMs": 3_400, "words": [{"text": "now", "startMs": 3_000, "endMs": 3_400}]},
            ]}

        grown = lyrics(1_000)
        refine_sustains.snap_line_ends(grown, [1_500])
        self.assertEqual(grown["lines"][0]["words"][0]["endMs"], 1_500)
        self.assertEqual(grown["lines"][0]["words"][0]["syllables"][0]["endMs"], 1_500)
        self.assertEqual(grown["lines"][0]["endMs"], 1_500)

        # Shortening is held to a tighter radius, and never crosses the next line.
        kept = lyrics(1_000)
        refine_sustains.snap_line_ends(kept, [600, 2_990])
        self.assertEqual(kept["lines"][0]["words"][0]["endMs"], 1_000)

    def test_held_note_reclaims_a_stretched_line_start(self):
        following = {"text": "la", "startMs": 1_000, "endMs": 2_500,
                     "syllables": [{"text": "la", "startMs": 1_000, "endMs": 2_500}]}
        refine_sustains.claim_from_following(following, 2_000)
        self.assertEqual(following["startMs"], 2_000)
        self.assertEqual(following["syllables"][0]["startMs"], 2_000)

        midi = np.full(100, 60.0)
        midi[60:] = 64.0
        active = np.ones(100, dtype=bool)
        # Voice runs on, but the pitch moves to the next word's note at frame 60.
        self.assertEqual(refine_sustains.held_note_end(midi, active, 30, 40, 99), 59)

    def test_first_word_left_at_the_previous_line_end_moves_up(self):
        lyrics = {"lines": [
            {"startMs": 0, "endMs": 2_000, "words": [{"text": "behind", "startMs": 1_000, "endMs": 2_000}]},
            {"startMs": 2_000, "endMs": 4_000, "words": [
                {"text": "but", "startMs": 2_010, "endMs": 2_200,
                 "syllables": [{"text": "but", "startMs": 2_010, "endMs": 2_200}]},
                {"text": "you", "startMs": 3_100, "endMs": 3_400}]},
        ]}
        refine_sustains.settle_line_starts(lyrics)
        first = lyrics["lines"][1]["words"][0]
        self.assertEqual((first["startMs"], first["endMs"]), (2_850, 3_100))
        self.assertEqual(first["syllables"][0]["startMs"], 2_850)

        # A first word sung after a real pause is left alone.
        lyrics["lines"][1]["words"][0].update(startMs=2_400, endMs=2_600)
        refine_sustains.settle_line_starts(lyrics)
        self.assertEqual(lyrics["lines"][1]["words"][0]["startMs"], 2_400)


if __name__ == "__main__":
    unittest.main()
