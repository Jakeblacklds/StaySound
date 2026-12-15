import hashlib
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from music_alignment import apply_alignment, encode, fuse, normalize, scan_update
from music_models import fetch, valid


class MusicAlignmentTests(unittest.TestCase):
    def test_scan_only_reports_a_phrase_for_a_matching_second_pass_chunk(self):
        edges = [(500, 700), (40100, 40300)]
        ids = [0, 3]
        self.assertEqual(scan_update(0.4, 50000, [], ids),
                         {"elapsedMs": 20000, "totalMs": 50000, "pass": 1, "line": None})
        self.assertIsNone(scan_update(0.8, 50000, edges, ids)["line"])
        self.assertEqual(scan_update(1, 50000, edges, ids),
                         {"elapsedMs": 50000, "totalMs": 50000, "pass": 2, "line": 3})

    def test_unicode_and_separator_lengths(self):
        self.assertEqual(normalize("¿OÍSTE?"), "oíste")
        self.assertEqual(normalize("We’ll"), "we'll")
        vocab = {char: i for i, char in enumerate("|síno")}
        ids, sizes = encode(["¡Sí!", "No."], vocab, True)
        self.assertEqual(ids, [0, 1, 2, 0, 3, 4, 0])
        self.assertEqual(sizes, [2, 2])
        for token in ["...", "á"]:
            with self.assertRaises(ValueError):
                encode([token], vocab, False)

    def test_corrected_starts_releases_and_review(self):
        self.assertEqual(fuse([(140, 160), (640, 680)], [(20, 800), (320, 480)], 900),
                         [(100, 500, 0, None), (500, 540, 200, "disagreement")])

    def test_never_save_incomplete_or_collapsed_words(self):
        with self.assertRaises(ValueError):
            fuse([(40, 200)], [], 300)
        with self.assertRaises(ValueError):
            fuse([(40, 200), (60, 220)], [(0, 100), (20, 120)], 300)
        with self.assertRaises(ValueError):
            fuse([(300, 400)], [(300, 400)], 300)

    @patch("music_alignment.decode", return_value=[(80, 180)])
    def test_echo_overlaps_lead_without_moving_it(self, decode):
        words = [{"text": "sí", "syllables": [1]}, {"text": "(oh)", "background": True}]
        obj = {"lines": [{"words": words}]}
        apply_alignment(obj, [(140, 240)], [(20, 320)], 1000, [0] * 50, {})
        self.assertEqual(words[0]["startMs"], 100)
        self.assertEqual(words[0]["syllables"], [])
        self.assertEqual(words[1]["timingReview"], "backing")
        self.assertEqual(obj["lines"][0]["startMs"], 80)
        self.assertEqual(obj["lines"][0]["endMs"], 320)
        self.assertEqual(decode.call_args.args[1], ["(oh)"])

    def test_only_disputed_repeat_is_flagged(self):
        obj = {"lines": [{"words": [{"text": t} for t in row.split()]}
                         for row in ["Aquí y ahora", "aquí y ahora."]]}
        music = [(i + 40, i + 60) for i in range(500, 3500, 500)]
        sylla = [(i - 80, i + 260) for i in range(500, 3500, 500)]
        sylla[3] = (1720, 2260)
        apply_alignment(obj, music, sylla, 4000)
        self.assertEqual(obj["lines"][1]["words"][0]["timingReview"], "repeat")
        self.assertNotIn("timingReview", obj["lines"][0]["words"][0])

    @patch("music_models.subprocess.Popen")
    def test_reuse_verified_files_and_recover_finished_download(self, popen):
        digest = hashlib.sha256(b"verified").hexdigest()
        with TemporaryDirectory() as directory:
            path = Path(directory) / "model.safetensors"
            path.write_bytes(b"corrupt")
            self.assertFalse(valid(path, digest))
            path.with_suffix(".safetensors.partial").write_bytes(b"verified")
            fetch("unused", path, digest, None)
            self.assertTrue(valid(path, digest))
            fetch("unused", path, digest, None)
            popen.assert_not_called()


class PhrasingTests(unittest.TestCase):
    def setUp(self):
        import numpy as np
        from music_phrasing import Voice
        t = np.arange(16000) / 16000
        self.tone = np.sin(2 * np.pi * 220 * t)
        self.voice = Voice(self.tone)

    def test_legato_and_line_break(self):
        self.assertEqual(self.voice.release(300, 430, True), 430)
        self.assertEqual(self.voice.release(300, 430, False), 300)
        self.assertEqual(self.voice.release(300, 900, True), 300)

    def test_pause_and_held_note(self):
        from music_phrasing import Voice
        self.tone[4800:7200] = 0
        voice = Voice(self.tone)
        self.assertEqual(voice.release(300, 450, True), 300)
        self.assertTrue(270 <= voice.release(180, 600, False) <= 320)

    def test_syllable_requires_text_and_acoustic_evidence(self):
        w = dict(text="casa", startMs=100, endMs=500)
        self.voice.flux[:] = 0
        self.voice.split(w, ["ca", "sa"], [100, 160, 300, 380], normalize)
        self.assertNotIn("syllabic", w)
        self.voice.flux[31] = .2
        self.voice.split(w, ["ca", "sa"], [100, 160, None, 380], normalize)
        self.assertNotIn("syllabic", w)
        self.voice.split(w, ["ca", "sa"], [100, 160, 300, 380], normalize)
        self.assertEqual([(s["startMs"], s["endMs"]) for s in w["syllables"]], [(100, 310), (310, 500)])

    def test_fallback_preserves_lead_starts_echo_and_long_pause(self):
        from music_phrasing import refine
        words = [dict(startMs=0, endMs=110), dict(startMs=20, endMs=300, background=True),
                 dict(startMs=190, endMs=340), dict(startMs=720, endMs=900)]
        lyrics = dict(lines=[dict(words=words, endMs=900)], alignmentNotes=[])
        refine(lyrics, None, [], [], normalize, 1000)
        self.assertEqual([w["endMs"] for w in words], [190, 300, 340, 900])
        self.assertEqual([w["startMs"] for w in words], [0, 20, 190, 720])
