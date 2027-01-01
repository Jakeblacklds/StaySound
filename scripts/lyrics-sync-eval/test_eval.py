import json
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import common
import ends
from harness import alignment_input, valid_timing
from music_release import recover_releases
import jamendo
from jamendo_score import CALIBRATION, TEST, apply_onsets, candidate, errors, load_edges


class ScoringTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)

    def test_no_timestamps_in_plain_input_and_only_releases_before_a_pause(self):
        (self.root / "song.words.txt").write_text("la\nla\nla\n")
        (self.root / "song.csv").write_text("word_start,word_end,line_end\n"
                                            "0,0.3,nan\n0.3,0.6,0.6\n1,1.3,1.3\n")
        with patch.object(jamendo, "ROOT", self.root):
            tokens, lines, starts, releases = jamendo.reference("song")
        self.assertEqual(tokens, ["la"] * 3)
        self.assertEqual(lines, [{"text": "la la"}, {"text": "la"}])
        self.assertEqual(starts, [0, 300, 1000])
        self.assertEqual(releases, {1: 600})
        self.assertFalse(set(CALIBRATION) & set(TEST))

    def test_calibration_preserves_releases_and_prevents_flashes(self):
        self.assertEqual(apply_onsets([(0, 300), (310, 340), (450, 900)], [80, 390, 530]),
                         [(80, 300), (390, 430), (530, 900)])
        self.assertEqual(apply_onsets([(0, 350), (360, 590)], [0, 320]), [(0, 320), (320, 590)])
        with self.assertRaises(ValueError):
            apply_onsets([(0, 100), (200, 400)], [50, 70])

    def test_fusion_uses_sylla_releases(self):
        (self.root / "mix.json").write_text("[[100, 950]]")
        (self.root / "music.json").write_text("[[240, 260]]")
        edges = candidate(self.root, "fusion", ["la"], True)
        self.assertEqual(edges, [(190, 950)])
        self.assertEqual(errors(edges, [200], {0: 940}), ([-10], [10]))

    def test_voice_offsets_respect_next_onset_and_text(self):
        spans = [(0, 100), (300, 400)]
        lines = [{"text": "ya va"}]
        self.assertEqual(recover_releases(spans, lines, [500, 700]), [(0, 300), (300, 500)])
        with self.assertRaises(ValueError):
            recover_releases(spans, [{"text": "otra"}], [])

    def test_tail_is_not_hidden_by_averaging_or_small_samples(self):
        values = common.stats([5, -500])
        self.assertEqual(values["p95"], 500)
        self.assertEqual(values[">=500"], 1)

    def test_mfa_shortening_a_line_past_its_words_uses_draft(self):
        line = {"startMs": 165720, "endMs": 165750,
                "words": [{"startMs": 165720, "endMs": 165760, "text": "ah"}]}
        data = {"lines": [line]}
        self.assertFalse(valid_timing(data))
        (self.root / "mfa.json").write_text(json.dumps(data))
        line["endMs"] = 165760
        (self.root / "retimed.json").write_text(json.dumps(data))
        baseline = alignment_input(self.root)
        self.assertEqual(baseline["alignment"], "word-timing-fallback")
        self.assertTrue(valid_timing(baseline))

    def test_nested_note_must_fit_syllable(self):
        note = {"startMs": 10, "endMs": 100, "confidence": 0.7, "pitchMidi": 62}
        syllable = {"startMs": 0, "endMs": 90, "notes": [note]}
        word = {"startMs": 0, "endMs": 110, "syllables": [syllable]}
        data = {"lines": [{"startMs": 0, "endMs": 110, "words": [word]}]}
        self.assertFalse(valid_timing(data))
        note["endMs"] = 90
        self.assertTrue(valid_timing(data))

    def test_missing_reordered_and_collapsed_predictions_fail(self):
        for bad in [[], [[10, 10]], [[0, float("inf")]], {"lines": [{"words": [{"text": "otra"}]}]}]:
            (self.root / "exp.json").write_text(json.dumps(bad))
            with self.assertRaises(ValueError):
                load_edges(self.root, "exp", ["la"])

    def test_unmatched_last_word_does_not_make_penultimate_word_a_release(self):
        reference = [{"time": 0, "syllabus": [{"text": "go ", "time": 0, "duration": 100},
                                             {"text": "now", "time": 100, "duration": 100}]},
                     {"time": 1000, "syllabus": [{"text": "hey", "time": 1000, "duration": 200}]}]
        (self.root / "refs").mkdir()
        ref = self.root / "refs/shivers.json"
        ref.write_text(json.dumps({"type": "Word", "lyrics": reference}))
        lyrics = {"lines": [{"words": [{"text": "go", "startMs": 0, "endMs": 110}]}]}
        with patch.object(common, "DATA", self.root), patch.object(ends, "DATA", self.root):
            self.assertEqual(ends.end_errors("shivers", lyrics), [])
            ref.write_text(json.dumps({"type": "Line", "lyrics": reference}))
            with self.assertRaises(ValueError):
                common.reference_words("shivers")

    def test_pooled_score_skips_known_offsets_and_tracks_coverage(self):
        (self.root / "refs").mkdir()
        for key, time in [("shivers", 50), ("mevoy", 5000)]:
            folder = self.root / "runs/test" / key
            folder.mkdir(parents=True)
            (folder / "exp.json").write_text(json.dumps({"lines": [{"words": [
                {"text": "go", "startMs": time, "endMs": time + 50}]}]}))
            (self.root / f"refs/{key}.json").write_text(json.dumps({"type": "Word", "lyrics": [
                {"syllabus": [{"text": "go ", "time": 0}, {"text": "now", "time": 100}]}]}))
        summary = subprocess.check_output([sys.executable, str(common.HERE / "summarize.py"), "test"],
                                          env={**os.environ, "LYRICS_EVAL_DATA": str(self.root)}, text=True)
        self.assertIn("matched 1/2", summary)
        self.assertIn("shivers:50/50", summary)
        self.assertNotIn("mevoy", summary)
