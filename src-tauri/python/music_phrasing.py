"""Refine releases and syllable boundaries without moving any word onset."""
import numpy as np

HOP = 10


class Voice:
    def __init__(self, samples):
        # 32 ms Hann windows every 10 ms. Chunk the transforms for long songs.
        windows = np.lib.stride_tricks.sliding_window_view(np.pad(samples, 256), 512)[::160]
        self.db = 10 * np.log10(np.einsum('ij,ij->i', windows, windows) / 512 + 1e-12)
        self.floor = np.percentile(self.db, 95) - 31
        self.flux = np.zeros(len(windows))
        self.pitch = np.zeros(len(windows))
        taper = np.hanning(512)
        for i in range(0, len(windows), 512):
            frames = windows[max(0, i-1):i+512]
            power = abs(np.fft.rfft(frames * taper, 1024)) ** 2
            spectrum = np.log1p(10 * np.sqrt(power[:, 4:480:2]))
            self.flux[max(1, i):i+512] = np.maximum(np.diff(spectrum, axis=0), 0).mean(axis=1)
            # Periodicity via autocorrelation of the harmonic spectrum, 80–800 Hz.
            ac = np.fft.irfft(power)
            peaks = ac[:, 20:201]
            local = (peaks > ac[:, 19:200]) & (peaks >= ac[:, 21:202])
            lag = np.argmax(np.where(local, peaks, 0), axis=1) + 20
            strength = ac[np.arange(len(lag)), lag] / (ac[:, 0] + 1e-12)
            self.pitch[max(0, i-1):i+512] = np.where(strength > .48, 16000 / lag, 0)

    def release(self, end, limit, same_line):
        gap = limit - end
        if gap <= 0:
            return end
        i = end // HOP
        context = self.db[max(0, i-14):i+1]
        if not len(context) or context.max() < self.floor:
            return end
        threshold = max(self.floor, context.max() - 22)
        levels = self.db[i:min(limit // HOP, i+45)]
        quiet = levels < threshold
        pause = len(quiet) >= 7 and np.convolve(quiet.astype(int), np.ones(7), 'valid').max() >= 7
        if same_line and gap <= 150 and not pause:
            return limit
        # Only extend a sustained voiced tail while its pitch remains continuous.
        before = self.pitch[max(0, i-6):i+1]
        pitched = before[before > 0]
        if len(pitched) < 4:
            return end
        pitch = np.median(pitched)
        last = 0
        for j, f in enumerate(self.pitch[i:i+len(levels)]):
            if j - last > 3:
                break
            if not quiet[j] and .88 * pitch <= f <= 1.14 * pitch:
                last = j
        if same_line and gap <= 280 and not pause and last * HOP >= gap - 40:
            return limit
        # Leave the original release if no actual decay follows the sustained tone.
        if last >= 6 and quiet[last+1:last+9].sum() >= 6:
            return min(limit, end + last * HOP)
        return end

    def split(self, word, pieces, chars, normalize):
        start, end = word["startMs"], word["endMs"]
        if len(pieces) < 2 or word.get("timingReview") or end-start < max(260, 85*len(pieces)):
            return
        if "".join(pieces) != word["text"] or "".join(map(normalize, pieces)) != normalize(word["text"]):
            return
        cuts = [start]
        cursor = 0
        for piece in pieces[:-1]:
            cursor += len(normalize(piece))
            if cursor >= len(chars) or chars[cursor] is None:
                return
            expected = chars[cursor] // HOP
            left = max(expected - 5, (cuts[-1]+69)//HOP)
            right = min(expected + 6, (end-60)//HOP + 1, len(self.flux))
            if right <= left:
                return
            strength = self.flux[left:right]
            best = left + int(np.argmax(strength / (1 + .15 * abs(np.arange(left, right)-expected))))
            if self.db[best] < self.floor or self.flux[best] < .015:
                return
            cuts.append(best * HOP)
        cuts.append(end)
        word["syllabic"] = True
        word["syllables"] = [dict(text=t, startMs=a, endMs=b, phones=[])
                             for t, a, b in zip(pieces, cuts, cuts[1:])]


def refine(lyrics, samples, parts, anchors, normalize, duration):
    voice = Voice(samples) if samples is not None else None
    if voice is None:
        lyrics["alignmentNotes"].append("Sin voz aislada. Solo se unieron huecos de hasta 100 ms.")
    lead = [(line, w) for line in lyrics["lines"] for w in line["words"] if not w.get("background")]
    for i, (line, word) in enumerate(lead):
        next_line, following = lead[i+1] if i+1 < len(lead) else (None, None)
        same = next_line is line
        limit = following["startMs"] if following else duration
        end = word["endMs"]
        if voice is None:
            if same and 0 < limit-end <= 100:
                word["endMs"] = limit
        else:
            word["endMs"] = voice.release(end, limit, same)
            voice.split(word, parts[i], anchors[i], normalize)
        line["endMs"] = max(line["endMs"], word["endMs"])
