"""Vendor a standalone StaySync release into Tauri, or check for drift."""
import argparse
from pathlib import Path

parser = argparse.ArgumentParser()
parser.add_argument("project", type=Path, help="StaySync source checkout")
parser.add_argument("--check", action="store_true")
args = parser.parse_args()
dest = Path(__file__).resolve().parents[1] / "src-tauri/python"
for name in ("music_alignment.py", "music_models.py", "music_phrasing.py", "music_cache.py", "music_inference.py", "music_recovery.py"):
    data = (args.project / "staysync" / name).read_bytes()
    target = dest / name
    if args.check:
        if not target.is_file() or target.read_bytes() != data:
            raise SystemExit(f"Core differs from StaySync: {name}")
    else:
        target.write_bytes(data)
