"""Write each separated vocal as raw 16 kHz mono float32 for the Node checks."""
import librosa, numpy as np
from common import DATA, SONGS, vocals
(DATA / "pcm").mkdir(exist_ok=True)
for sid in SONGS:
    out = DATA / "pcm" / f"{sid}.f32"
    if not out.exists():
        y, _ = librosa.load(vocals(sid), sr=16000, mono=True)
        y.astype(np.float32).tofile(out)
