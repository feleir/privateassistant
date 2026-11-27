"""Shared pieces of the wake-word model comparison (wake_compare.py): the owner's takes, rooms and noise, and the
detectors under test behind one interface, each run on a continuous stream the way the app runs its detector.

Nothing here holds audio. The owner's takes are read from ~/.cache/privateassistant-wake/owner-takes/*/ (what
"Teach it your voice" keeps with "Keep the recordings" on, copied off the tablet with consent): phrase-N.pcm are the
prompted takes of the wake phrase, other-N.pcm the prompted non-phrase clips ("Computer", "The computer is over
there.", free talk). 16 kHz mono 16-bit PCM from the app's own AudioRecord.
"""
import glob
import os
import time

import numpy as np
import soundfile as sf

SR = 16000
HOME = os.path.expanduser("~")
WAKE = f"{HOME}/.cache/privateassistant-wake"
OWNER = f"{WAKE}/owner-takes"
DL = f"{WAKE}/dl"
KWS_MODEL = f"{HOME}/.cache/privateassistant/models/kws-dl/extract/sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01"
# The app's built speech models (Moonshine Tiny, the Cori voice): app/build/speechModels/models of a checkout that has
# built the app. A worktree has none of its own, so point APP_MODELS at the main checkout's.
APP_MODELS = os.environ.get("APP_MODELS", os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
                                                       "app", "build", "speechModels", "models"))
MOONSHINE = f"{APP_MODELS}/sherpa-onnx-moonshine-tiny-en-int8"
CORI = f"{APP_MODELS}/vits-piper-en_GB-cori-medium"
PROXY = f"{HOME}/.cache/privateassistant/wake-lab/audio"
STANDARD = "▁HE Y ▁COMP U TER"
PHRASE = "hey computer"
REFRACTORY = 2.0  # after a wake the app listens for the command; a second fire inside 2 s is the same event


def pcm(path):
    return np.fromfile(path, dtype="<i2").astype(np.float32) / 32768


def load(path):
    if path.endswith(".pcm"):
        return pcm(path)
    x, sr = sf.read(path, dtype="float32")
    x = x if x.ndim == 1 else x[:, 0]
    if sr != SR:
        from piper_synth import resample
        x = resample(x, sr, SR)
    return x


# ---------------------------------------------------------------- the owner's takes

def owner_clips():
    """Every session folder's clips: [{"id": "2026-11-27/phrase-0", "kind": "phrase"|"other", "audio": ...}]."""
    out = []
    for d in sorted(glob.glob(f"{OWNER}/*/")):
        for f in sorted(glob.glob(d + "*.pcm")):
            name = os.path.basename(f)[:-4]
            out.append({"id": f"{os.path.basename(d[:-1])}/{name}", "kind": name.split("-")[0], "audio": pcm(f)})
    return out


def check_labels(clips, decoder, moonshine):
    """A prompted "other" clip that both the wake model (as a recogniser) and Moonshine hear as exactly the phrase is
    a take of the phrase said in the wrong slot, not a negative. Returns {id: reason} for such clips; the caller
    relabels them as positives ("unprompted" takes)."""
    out = {}
    for c in clips:
        if c["kind"] != "other":
            continue
        heard = decoder.variants(c["audio"])
        text = moonshine.text(c["audio"])
        norm = "".join(ch for ch in text.lower() if ch.isalpha() or ch == " ").split()
        if STANDARD in heard and norm == PHRASE.split():
            out[c["id"]] = f"wake model heard {heard[0]!r}, Moonshine {text!r}"
    return out


# ---------------------------------------------------------------- rooms and noise

def rirs(n, seed):
    """Kitchen-sized rooms (pyroomacoustics image method): 3-6 m x 3-6 m x 2.4-3 m, RT60 0.25-0.7 s, talker
    1-4 m from the tablet. Seed 1 is for testing, 2 for training: they never share a room."""
    import pyroomacoustics as pra
    rng = np.random.default_rng(seed)
    out = []
    while len(out) < n:
        dims = [rng.uniform(3, 6), rng.uniform(3, 6), rng.uniform(2.4, 3.0)]
        rt60 = rng.uniform(0.25, 0.7)
        try:
            e, order = pra.inverse_sabine(rt60, dims)
        except ValueError:
            continue
        room = pra.ShoeBox(dims, fs=SR, materials=pra.Material(e), max_order=min(order, 12))
        mic = [rng.uniform(0.5, dims[0] - 0.5), rng.uniform(0.5, dims[1] - 0.5), rng.uniform(0.8, 1.2)]
        for _ in range(20):
            src = [rng.uniform(0.3, dims[0] - 0.3), rng.uniform(0.3, dims[1] - 0.3), rng.uniform(1.3, 1.8)]
            dist = np.linalg.norm(np.subtract(src, mic))
            if 1.0 <= dist <= 4.0:
                break
        else:
            continue
        room.add_source(src)
        room.add_microphone(mic)
        room.compute_rir()
        h = np.asarray(room.rir[0][0], dtype=np.float32)
        out.append({"h": h / (np.max(np.abs(h)) or 1), "rt60": rt60, "dist": float(dist)})
    return out


def reverb(x, h):
    from scipy.signal import fftconvolve
    y = fftconvolve(x, h)[: len(x) + len(h) // 2].astype(np.float32)
    return y * (np.max(np.abs(x)) / (np.max(np.abs(y)) or 1))


def speed(x, f):
    n = int(len(x) / f)
    return np.interp(np.arange(n) * f, np.arange(len(x)), x).astype(np.float32)


def rms(x):
    return float(np.sqrt(np.mean(x.astype(np.float64) ** 2)) + 1e-9)


def colored(n, rng, alpha=1.0):
    """1/f^alpha noise (alpha 1 pink, 2 brown): fridges, extractor fans, traffic."""
    f = np.fft.rfftfreq(n)
    f[0] = f[1]
    spec = (rng.standard_normal(len(f)) + 1j * rng.standard_normal(len(f))) / f ** (alpha / 2)
    y = np.fft.irfft(spec, n).astype(np.float32)
    return y / (rms(y) or 1) * 0.05


class Background:
    """One long array of background audio and a random window of it."""

    def __init__(self, x, name):
        self.x, self.name = x.astype(np.float32), name

    def take(self, n, rng):
        if len(self.x) <= n:
            return np.resize(self.x, n)
        s = rng.integers(0, len(self.x) - n)
        return self.x[s:s + n]

    @staticmethod
    def from_files(paths, name, limit_s=None, gap=0.3):
        parts, total = [], 0
        for p in paths:
            x = load(p)
            parts += [x / (rms(x) or 1) * 0.05, np.zeros(int(SR * gap), np.float32)]
            total += len(x)
            if limit_s and total > limit_s * SR:
                break
        return Background(np.concatenate(parts), name)


def librispeech(split):
    return sorted(glob.glob(f"{WAKE}/corpora/LibriSpeech/{split}/*/*/*.flac"))


def fleurs():
    return sorted(glob.glob(f"{WAKE}/corpora/fleurs-es/dev/*.wav"))


def mix(x, bg, snr_db):
    """x with bg (same length) at snr_db, the speech's level kept."""
    return (x + bg * (rms(x) / rms(bg)) / 10 ** (snr_db / 20)).astype(np.float32)


def scale_to(x, peak):
    return (x * (peak / (np.max(np.abs(x)) or 1))).astype(np.float32)


# ---------------------------------------------------------------- detectors

class Detector:
    """run(x) -> list of times (s) at which it would wake, fed as the app feeds it (a continuous stream; after a
    wake the stream starts afresh and nothing within REFRACTORY counts again)."""
    name = "?"
    cost_ms = 0.0  # extra time from the end of the phrase to the wake, besides the stream's own delay


class Kws(Detector):
    def __init__(self, lines, name, model=KWS_MODEL, threads=1, int8=False, paths=4, boost=1.0):
        import sherpa_onnx
        import tempfile
        from decode import DEC, ENC, JOIN
        sfx = (lambda f: f.replace(".onnx", ".int8.onnx")) if int8 else (lambda f: f)
        d = tempfile.mkdtemp()
        kw = os.path.join(d, "keywords.txt")
        with open(kw, "w") as f:
            for t, th in lines:
                f.write(f"{t} #{th:.4f} @wake\n")
        self.lines, self.name = lines, name
        self.kws = sherpa_onnx.KeywordSpotter(
            tokens=f"{model}/tokens.txt", encoder=f"{model}/{sfx(ENC)}", decoder=f"{model}/{sfx(DEC)}",
            joiner=f"{model}/{sfx(JOIN)}", keywords_file=kw, num_threads=threads, keywords_score=boost,
            keywords_threshold=0.25, max_active_paths=paths,
        )

    def run(self, x, chunk=SR // 10):
        s = self.kws.create_stream()
        fires, last = [], -1e9
        x = np.concatenate([x, np.zeros(int(SR * 0.6), np.float32)])
        for i in range(0, len(x), chunk):
            s.accept_waveform(SR, x[i:i + chunk])
            while self.kws.is_ready(s):
                self.kws.decode_stream(s)
                if self.kws.get_result(s):
                    t = min(i + chunk, len(x)) / SR
                    if t - last >= REFRACTORY:
                        fires.append(t)
                        last = t
                    s = self.kws.create_stream()
                    # The fresh stream starts at this chunk's end; later times keep counting from the clip start.
        return fires


class Moonshine:
    def __init__(self, model=MOONSHINE, threads=2):
        import sherpa_onnx
        self.r = sherpa_onnx.OfflineRecognizer.from_moonshine(
            preprocessor=f"{model}/preprocess.onnx", encoder=f"{model}/encode.int8.onnx",
            uncached_decoder=f"{model}/uncached_decode.int8.onnx", cached_decoder=f"{model}/cached_decode.int8.onnx",
            tokens=f"{model}/tokens.txt", num_threads=threads)

    def text(self, x, pad=0.25):
        z = np.zeros(int(SR * pad), np.float32)
        s = self.r.create_stream()
        s.accept_waveform(SR, np.concatenate([z, x, z]))
        self.r.decode_stream(s)
        return s.result.text


def words(text):
    return "".join(ch for ch in text.lower() if ch.isalpha() or ch == " ").split()


def phrase_match(text, phrase=PHRASE):
    """Moonshine's text is taken as the phrase when it ends with the phrase's last word and has no more words than
    the phrase: any first word is allowed (the owner's "hey" comes out as "pay", "they", "take"), "the computer is
    over there" is not. Generic: built from the phrase, no accent spellings."""
    w, p = words(text), phrase.split()
    return bool(w) and w[-1] == p[-1] and len(w) <= len(p)


class TwoStage(Detector):
    """A permissive first stage (the wake model at lower bars) whose every wake is checked by Moonshine Tiny on the
    last `window` seconds of audio; only wakes Moonshine agrees with count."""

    def __init__(self, first, moonshine, name, window=2.0):
        self.first, self.ms, self.name, self.window = first, moonshine, name, window
        self.checks, self.check_s = 0, 0.0

    def run(self, x):
        out = []
        self.last_first = self.first.run(x)
        for t in self.last_first:
            seg = x[max(0, int((t - self.window) * SR)):int(t * SR)]
            t0 = time.perf_counter()
            ok = phrase_match(self.ms.text(seg))
            self.check_s += time.perf_counter() - t0
            self.checks += 1
            if ok:
                out.append(t)
        return out

    @property
    def cost_ms(self):
        return 1000 * self.check_s / max(1, self.checks)


def speech_segments(x, model=f"{APP_MODELS}/silero_vad.onnx"):
    """Silero voice detection as the app configures it (SileroSegmenter): [(start s, end s)]."""
    import sherpa_onnx
    cfg = sherpa_onnx.VadModelConfig()
    cfg.silero_vad.model = model
    cfg.silero_vad.threshold = 0.5
    cfg.silero_vad.min_silence_duration = 0.7
    cfg.silero_vad.min_speech_duration = 0.15
    cfg.silero_vad.window_size = 512
    cfg.silero_vad.max_speech_duration = 15
    cfg.sample_rate = SR
    cfg.num_threads = 1
    vad = sherpa_onnx.VoiceActivityDetector(cfg, buffer_size_in_seconds=60)
    out = []

    def drain():
        while not vad.empty():
            s = vad.front
            out.append((s.start / SR, (s.start + len(s.samples)) / SR))
            vad.pop()
    for i in range(0, len(x), 512):
        vad.accept_waveform(x[i:i + 512])
        drain()
    vad.flush()
    drain()
    return out


class CatchUp(Detector):
    """The proposed fix for the spotter's blind slot: the always-on spotter as today, plus a second look. When voice
    detection closes a short speech segment (at most `longest` s, the length of a wake phrase with some slack) and
    the spotter did not wake during it, the segment, from 0.3 s before it, is run through a fresh spotter stream.
    A stream that starts 0.3 s before the speech is never in the blind slot (kws_dead_zone.py). A wake found this
    way comes when voice detection closes the segment: 0.7 s of silence after the phrase."""

    def __init__(self, main, second, name, longest=3.0):
        self.main, self.second, self.name, self.longest = main, second, name, longest
        self.checks, self.check_s, self.recovered = 0, 0.0, 0

    def run(self, x):
        fires = list(self.main.run(x))
        self.last_first = list(fires)
        for start, end in speech_segments(x):
            if end - start > self.longest or any(start <= f <= end + 0.8 for f in fires):
                continue
            seg = x[max(0, int((start - 0.3) * SR)):int((end + 0.3) * SR)]
            t0 = time.perf_counter()
            hit = bool(self.second.run(seg))
            self.check_s += time.perf_counter() - t0
            self.checks += 1
            if hit:
                self.recovered += 1
                fires.append(end + 0.7)
        fires.sort()
        out, last = [], -1e9
        for f in fires:
            if f - last >= REFRACTORY:
                out.append(f)
                last = f
        return out

    @property
    def cost_ms(self):
        return 1000 * self.check_s / max(1, self.checks)


class Oww(Detector):
    """An openWakeWord model: the shared melspectrogram and speech-embedding models, then a small classifier on the
    last 16 embeddings (1.28 s). Scores every 80 ms; a wake when the score reaches the bar."""

    def __init__(self, head_onnx, threshold, name, feats=None):
        import onnxruntime as ort
        self.feats = feats or OwwFeatures()
        so = ort.SessionOptions()
        so.intra_op_num_threads = 1
        self.head = ort.InferenceSession(head_onnx, so, providers=["CPUExecutionProvider"])
        self.inp = self.head.get_inputs()[0].name
        self.threshold, self.name = threshold, name

    def scores(self, x):
        emb = self.feats.embeddings(x)  # (T, 96), one per 80 ms
        if len(emb) < 16:
            return np.zeros(0), 0.0
        win = np.lib.stride_tricks.sliding_window_view(emb, (16, 96))[:, 0]  # (T-15, 16, 96)
        p = self.head.run(None, {self.inp: win.astype(np.float32)})[0].reshape(-1)
        return p, self.feats.t0

    def run(self, x):
        p, t0 = self.scores(np.concatenate([x, np.zeros(int(SR * 0.3), np.float32)]))
        return fires_from_scores(p, self.threshold, t0)


def fires_from_scores(p, threshold, t0, hop=0.08):
    out, last = [], -1e9
    for i in np.nonzero(p >= threshold)[0]:
        t = t0 + (i + 16) * hop
        if t - last >= REFRACTORY:
            out.append(t)
            last = t
    return out


class OwwFeatures:
    """openWakeWord's two shared front-end models (v0.5.1 release), run as its streaming code does: 32 mel bands per
    10 ms, the embedding model on 76 frames (0.775 s) every 8 frames (80 ms)."""

    def __init__(self, d=f"{DL}/oww-models", threads=1):
        import onnxruntime as ort
        so = ort.SessionOptions()
        so.intra_op_num_threads = threads
        so.inter_op_num_threads = 1
        self.mel = ort.InferenceSession(f"{d}/melspectrogram.onnx", so, providers=["CPUExecutionProvider"])
        self.emb = ort.InferenceSession(f"{d}/embedding_model.onnx", so, providers=["CPUExecutionProvider"])
        self.t0 = 0.0

    def melspec(self, x):
        y = (np.clip(x, -1, 1) * 32767).astype(np.float32)[None]
        m = self.mel.run(None, {"input": y})[0].squeeze()
        return m / 10 + 2  # openWakeWord's own scaling to match the embedding model's training

    def embeddings(self, x, batch=512):
        m = self.melspec(x)
        if len(m) < 76:
            return np.zeros((0, 96), np.float32)
        idx = range(0, len(m) - 76 + 1, 8)
        wins = np.stack([m[i:i + 76] for i in idx])[:, :, :, None].astype(np.float32)
        out = [self.emb.run(None, {"input_1": wins[i:i + batch]})[0].squeeze(axis=(1, 2)) for i in range(0, len(wins), batch)]
        # Embedding k covers mel frames 8k .. 8k+75, i.e. audio up to (8k+76) x 10 ms.
        self.t0 = 0.76 - 0.08
        return np.concatenate(out).reshape(-1, 96)
