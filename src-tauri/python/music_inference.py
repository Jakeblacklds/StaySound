"""FP32 singing inference. Sessions are sequential and never retain song inputs."""
from concurrent.futures import ThreadPoolExecutor
import gc
import json
import math
from pathlib import Path
from typing import NamedTuple

if __package__:
    from .music_cache import ScoreCache
    from .music_models import install, progress
else:
    from music_cache import ScoreCache
    from music_models import install, progress


def preload_encoder():
    from transformers import SeamlessM4TFeatureExtractor, Wav2Vec2BertForCTC
    return SeamlessM4TFeatureExtractor, Wav2Vec2BertForCTC


class Window(NamedTuple):
    inputs: dict
    keep: slice
    end: int


class SingingAligner:
    def __init__(self, root, music=False, backing=False):
        import torch
        SeamlessM4TFeatureExtractor, Wav2Vec2BertForCTC = preload_encoder()
        self.music = music
        model_dir = root / ("music" if music else "sylla")
        self.vocab = json.loads((model_dir / "vocab.json").read_text())
        self.features = SeamlessM4TFeatureExtractor.from_pretrained(model_dir, local_files_only=True)
        self.device = "mps" if torch.backends.mps.is_available() else "cpu"
        self.model = Wav2Vec2BertForCTC.from_pretrained(
            model_dir, local_files_only=True, use_safetensors=True,
        ).eval().to(self.device)
        self.background = None
        if backing:
            from safetensors.torch import load_file
            self.background = torch.nn.Linear(self.model.config.hidden_size, len(self.vocab))
            self.background.load_state_dict(load_file(str(model_dir / "bg_head.safetensors")))
            self.background.eval().to(self.device)

    def _windows(self, samples, frames, features):
        import numpy as np
        # Only batch equal-length windows. Never pad a short tail into a longer context.
        frame, core, pad = 320, 1000, 100
        samples = np.pad(samples, (0, frames * frame + 400 - len(samples)))
        for start in range(0, frames, core):
            end = min(start + core, frames)
            left, right = max(start - pad, 0), min(end + pad, frames)
            if features is not None and start in features:
                inputs = features.pop(start)
            else:
                clip = samples[left * frame:right * frame + 400]
                inputs = self.features(clip, sampling_rate=16000, return_tensors="pt")
                if features is not None:
                    features[start] = inputs
            yield Window(inputs, slice(start-left, end-left), end)

    @staticmethod
    def _batches(windows, limit):
        pending = []
        for window in windows:
            if pending and (len(pending) == limit or
                            pending[0].inputs["input_features"].shape != window.inputs["input_features"].shape):
                yield pending
                pending = []
            pending.append(window)
        if pending:
            yield pending

    def emissions(self, samples, notify=None, features=None, batch_size=1):
        import torch
        frames = math.ceil(len(samples) / 320)
        lead, backing = [], []
        with torch.inference_mode():
            windows = self._windows(samples, frames, features)
            for group in self._batches(windows, batch_size):
                batch = {key: torch.cat([item.inputs[key] for item in group]).to(self.device)
                         for key in group[0].inputs}
                if self.background is not None:
                    hidden = self.model.wav2vec2_bert(**batch).last_hidden_state
                    logits = self.model.lm_head(hidden)
                    echoes = self.background(hidden)
                else:
                    logits = self.model(**batch).logits
                for i, (_, keep, end) in enumerate(group):
                    if self.background is not None:
                        backing.append(echoes[i, keep].float().cpu())
                    lead.append(logits[i, keep].float().cpu())
                    if notify:
                        notify(end / frames)

        def finish(chunks):
            result = torch.cat(chunks)
            if len(result) != frames or not torch.isfinite(result).all():
                raise ValueError("El modelo devolvió datos acústicos incompletos.")
            return result.log_softmax(-1)
        return finish(lead), finish(backing) if backing else None


class AcousticSession:
    """Keep at most one encoder per pass. A short-lived session releases each immediately."""

    def __init__(self, assets, *, resident=False, batch_size=1):
        import torch
        self.root = Path(assets)
        self.device = "mps" if torch.backends.mps.is_available() else "cpu"
        if batch_size not in (1, 2, 4):
            raise ValueError("Unsupported batch size")
        self.batch_size = batch_size
        self.resident = resident
        self.models = {}
        self.ready = False

    def _prepare(self):
        if not self.ready:
            with ThreadPoolExecutor(max_workers=1) as pool:
                ready = pool.submit(preload_encoder)
                install(self.root)
                ready.result()
            self.ready = self.resident

    def _encoder(self, music, backing):
        # Sylla's background head changes the forward path. Never reuse it for lead-only jobs.
        if music in self.models and (self.models[music].background is not None) != backing:
            del self.models[music]
            self._release()
        if music not in self.models:
            self.models[music] = SingingAligner(self.root, music, backing)
        return self.models[music]

    @staticmethod
    def _release():
        import torch
        gc.collect()
        if torch.backends.mps.is_available():
            torch.mps.empty_cache()

    def __enter__(self):
        return self

    def __exit__(self, *_):
        self.close()

    def close(self):
        self.models.clear()
        self.ready = False
        self._release()

    def passes(self, samples, backing, cache_dir, report):
        # The additional vocal head has a separate forward path. Keep it sequential.
        batch_size = 1 if backing else self.batch_size
        cache = ScoreCache(cache_dir, samples, backing, self.device, batch_size) if cache_dir else None
        hit = cache.load(self.root) if cache else None
        if hit:
            vocab, scores = hit
            progress(0.49, "Ajustando la letra con el análisis guardado · Music-CTC…")
            yield True, vocab, scores[0], None
            progress(0.73, "Ajustando la letra con el análisis guardado · Sylla…")
            yield False, vocab, scores[1], scores[2] if backing else None
            return

        self._prepare()
        features, scores = {}, []
        for music, name, start in [(True, "Music-CTC", 0.49), (False, "Sylla", 0.73)]:
            progress(start, f"Preparando {name}…")
            model = self._encoder(music, backing and not music)
            config = model.features.to_dict()
            config.pop("processor_class", None)
            if music:
                frontend = config
            elif config != frontend:
                features = None
            vocab = model.vocab
            def notify(fraction):
                report(start + fraction * 0.22, name, fraction)

            lead, background = model.emissions(samples, notify, features, batch_size)
            if cache:
                scores.append(lead)
                if background is not None:
                    scores.append(background)
            if not self.resident:
                del self.models[music], model
                self._release()
            yield music, vocab, lead, background
            del lead
        if cache:
            cache.save(scores)
