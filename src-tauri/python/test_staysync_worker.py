import io
import json
from contextlib import redirect_stdout
from pathlib import Path
import unittest
from unittest.mock import patch

from staysync_worker import serve


class WorkerTests(unittest.TestCase):
    @patch("staysync_worker.resident_budget", return_value=True)
    @patch("staysync_worker.process")
    def test_out_of_memory_falls_back_once_and_stays_serial(self, process, budget):
        process.side_effect = [RuntimeError("MPS backend out of memory"), {"a": 1}, {"b": 2}]
        output = io.StringIO()
        with redirect_stdout(output):
            serve("ffmpeg", Path("."), ["one", "two"])
        self.assertEqual([json.loads(line) for line in output.getvalue().splitlines()],
                         [{"result": {"a": 1}}, {"result": {"b": 2}}])
        first, retry, next_song = [call.args for call in process.call_args_list]
        self.assertEqual(first[0], retry[0])
        self.assertTrue(first[2].resident)
        self.assertFalse(retry[2].resident)
        self.assertEqual(retry[2].batch_size, 1)
        self.assertIs(retry[2], next_song[2])

    @patch("staysync_worker.process", side_effect=RuntimeError("bad model"))
    def test_model_error_stops_worker_without_replaying(self, process):
        output = io.StringIO()
        with redirect_stdout(output):
            serve("ffmpeg", Path("."), ["one", "two"])
        self.assertEqual(json.loads(output.getvalue()), {"error": "bad model"})
        process.assert_called_once()
