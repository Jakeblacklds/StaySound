"""Private newline-delimited JSON transport for StaySound on macOS."""
import json
from pathlib import Path
import subprocess
import sys

from music_alignment import align_draft, emit_scan
from music_inference import AcousticSession


def resident_budget():
    # Keep one model at a time on smaller Macs. Unknown hardware defaults to serial.
    try:
        size = subprocess.check_output(["/usr/sbin/sysctl", "-n", "hw.memsize"])
        return int(size) >= 16 * 1024**3
    except (OSError, ValueError, subprocess.CalledProcessError):
        return False


def process(line, ffmpeg, session):
    job = json.loads(line)
    return align_draft(ffmpeg, job["source"], job["lyrics"], session.root, job.get("vocals"),
                       cache_dir=session.root.parent / "cache", session=session, scan_progress=emit_scan)


def serve(ffmpeg, root, requests):
    assets = root / "assets"
    resident = resident_budget()
    session = AcousticSession(assets, resident=resident, batch_size=2 if resident else 1)
    for line in requests:
        try:
            try:
                result = process(line, ffmpeg, session)
            except RuntimeError as exc:
                if not session.resident or "out of memory" not in str(exc).lower():
                    raise
                result = None
            # Release the failed traceback and GPU allocations before retrying once.
            if result is None:
                session.close()
                session = AcousticSession(assets)
                result = process(line, ffmpeg, session)
            print(json.dumps({"result": result}, allow_nan=False), flush=True)
            del result, line
        except (ValueError, OSError, KeyError, RuntimeError, subprocess.SubprocessError) as exc:
            print(json.dumps({"error": str(exc)}), flush=True)
            return


if __name__ == "__main__":
    serve(sys.argv[1], Path(sys.argv[2]), sys.stdin)
