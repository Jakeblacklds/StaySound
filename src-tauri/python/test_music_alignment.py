import hashlib
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import Mock, patch

from music_alignment import apply_alignment, encode, fuse, normalize, scan_update
from music_cache import acoustic_key, read_scores, write_scores
from music_inference import AcousticSession, SingingAligner, Window
from music_models import fetch, valid


class InferenceTests(unittest.TestCase):
    def test_groups_only_matching_windows_in_order(self):
        def window(size, end):
            return Window({"input_features": Mock(shape=(1, size, 160))}, slice(0, size), end)
        windows = [window(n, i) for i, n in enumerate([1100, 1200, 1200, 1200, 312])]
        groups = SingingAligner._batches(windows, 2)
        self.assertEqual([[w.end for w in g] for g in groups], [[0], [1, 2], [3], [4]])

    @patch("music_inference.SingingAligner")
    @patch.object(AcousticSession, "_release")
    def test_reuse_and_replace_only_the_affected_encoder(self, release, factory):
        factory.side_effect = lambda root, music, backing: Mock(background=True if backing else None)
        with AcousticSession(".", resident=True, batch_size=2) as session:
            music = session._encoder(True, False)
            solo = session._encoder(False, False)
            self.assertIs(solo, session._encoder(False, False))
            chorus = session._encoder(False, True)
            self.assertIsNot(chorus, solo)
            self.assertIsNot(session._encoder(False, False), chorus)
            self.assertIs(music, session._encoder(True, False))
            self.assertEqual(factory.call_count, 4)
        self.assertFalse(session.models)
        self.assertFalse(session.ready)



class RecoveryTests(unittest.TestCase):
    def test_only_disputed_phrase_starts_with_right_anchor(self):
        from music_recovery import disputed_runs
        music = [(2000, 2100), (2400, 2520), (2900, 3000)]
        sylla = [(600, 850), (920, 1300), (2780, 3100)]
        self.assertEqual(list(disputed_runs(music, sylla, [0, 0, 0], -120)), [(0, 2)])
        self.assertFalse(list(disputed_runs(music[:2], sylla[:2], [0, 0], -120)))
        self.assertFalse(list(disputed_runs(sylla, music, [0, 0, 0], -120)))

    def test_reject_ambiguous_chorus(self):
        from music_recovery import locate_onset
        text = "brightstarbrightstar"
        times = list(range(0, 100*len(text), 100))
        args = (text, times, ["bright", "star"], [(0, 0)]*2, 0, 2)
        self.assertIsNone(locate_onset(*args, 0, 2200))
        self.assertEqual(locate_onset(*args, 950, 2100), 1000)

    def test_disputed_pair_requires_both_decoders_and_updates_characters_together(self):
        from music_recovery import recover
        import torch
        text = "brightstar"
        vocab = {c: i for i, c in enumerate(sorted(set(text)))}
        scores = torch.zeros(170, len(vocab))
        for i, c in enumerate(text):
            scores[100+i, vocab[c]] = 1
        edges = {True: [(2000, 2100), (2200, 2400), (2900, 3000)],
                 False: [(600, 850), (920, 1300), (2780, 3100)]}
        chars = {True: [[], [], []], False: [[], [], []]}
        def decode(segment, tokens, vocab, music, cuts):
            cuts.extend([[200], [400]])
            if not music and refuse:
                raise ValueError("No path")
            return [(200, 300), (400, 480)]
        for refuse in [True, False]:
            ids = recover({True: scores, False: scores}, ["bright", "star", "now"],
                          [0, 0, 0], vocab, edges, chars, decode=decode,
                          normalize=str.lower, frame_ms=20, shift=-120)
            self.assertEqual(ids, [] if refuse else [0])
            self.assertEqual(edges[False][0][0], 600 if refuse else 2000)
            self.assertEqual(chars[True][0], [] if refuse else [2000])
            self.assertEqual(edges[False][-1], (2780, 3100))


class MusicAlignmentTests(unittest.TestCase):
    def test_lossless_scores_and_invalidation(self):
        import numpy as np
        import torch
        samples = np.arange(10, dtype=np.float32)
        key = acoustic_key(samples, False, "cpu")
        self.assertNotEqual(key, acoustic_key(samples, True, "cpu"))
        self.assertNotEqual(key, acoustic_key(samples, False, "mps"))
        self.assertNotEqual(key, acoustic_key(samples, False, "cpu", 2))
        other = acoustic_key(samples + 1, False, "cpu")
        with TemporaryDirectory() as tmp:
            path = Path(tmp) / "last.f32"
            scores = [torch.randn(7, 11) for _ in range(3)]
            write_scores(path, key, scores)
            saved = read_scores(path, key, 7, 11, 3)
            for a, b in zip(scores, saved):
                self.assertTrue(torch.equal(a, b))
            self.assertIsNone(read_scores(path, other, 7, 11, 3))
            self.assertIsNone(read_scores(path, key, 7, 11, 2))
            data = bytearray(path.read_bytes())
            data[50] ^= 1
            path.write_bytes(data)
            self.assertIsNone(read_scores(path, key, 7, 11, 3))
            path.write_bytes(data[:40])
            self.assertIsNone(read_scores(path, key, 7, 11, 3))
            write_scores(path / "invalid", key, scores)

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
