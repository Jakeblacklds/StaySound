"""Single-entry cache of lossless, audio-only model outputs."""
import hashlib
import json
from pathlib import Path
import tempfile

if __package__:
    from .music_models import ASSETS, VOCAB
else:
    from music_models import ASSETS, VOCAB


def acoustic_key(samples, backing, device, batch_size=1):
    # Bump the schema when chunking, preprocessing or inference changes.
    from importlib.metadata import version
    versions = [version(pkg) for pkg in ("torch", "transformers", "numpy")]
    digest = hashlib.sha256(json.dumps(
        ["emissions-v1", ASSETS, versions, backing, device, batch_size], sort_keys=True).encode())
    digest.update(samples)
    return digest.digest()


def read_scores(path, key, frames, width, count):
    """Read fixed-size float32 matrices. Never deserialize executable objects."""
    import numpy as np
    import torch
    size = frames * width
    try:
        with path.open("rb") as stream:
            if stream.read(32) != key or path.stat().st_size != 64 + count * size * 4:
                return None
            digest = hashlib.sha256(key)
            result = []
            for _ in range(count):
                values = np.fromfile(stream, dtype=np.float32, count=size)
                if values.size != size:
                    return None
                digest.update(values)
                result.append(torch.from_numpy(values.reshape(frames, width)))
            return result if stream.read(32) == digest.digest() else None
    except OSError:
        return None


def write_scores(path, key, scores):
    # Keep just the most recent track. Failed writes must not affect alignment.
    tmp = None
    try:
        path.parent.mkdir(parents=True, exist_ok=True)
        with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as stream:
            tmp = Path(stream.name)
            stream.write(key)
            digest = hashlib.sha256(key)
            for score in scores:
                values = score.contiguous().numpy()
                digest.update(values)
                stream.write(values)
            stream.write(digest.digest())
        tmp.replace(path)
    except OSError:
        if tmp:
            try:
                tmp.unlink(missing_ok=True)
            except OSError:
                pass


class ScoreCache:
    def __init__(self, directory, samples, backing, device, batch_size):
        self.path = Path(directory) / "staysync-last.f32"
        self.key = acoustic_key(samples, backing, device, batch_size)
        self.frames = (len(samples) + 319) // 320
        self.count = 3 if backing else 2

    def load(self, root):
        try:
            raw = (root / "music" / "vocab.json").read_bytes()
        except OSError:
            return None
        if hashlib.sha256(raw).hexdigest() != VOCAB:
            return None
        if any(files["vocab.json"] != VOCAB for _, files in ASSETS.values()):
            return None
        vocab = json.loads(raw)
        scores = read_scores(self.path, self.key, self.frames, len(vocab), self.count)
        return (vocab, scores) if scores else None

    def save(self, scores):
        write_scores(self.path, self.key, scores)
