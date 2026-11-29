#!/usr/bin/env python3
"""Assembles the demo video from the frames DemoVideoFrames renders (run through scripts/demo-video.sh).

Reads <frames>/frames.tsv (one line per frame: file, ms, xfade_ms, wait, caption, voice, say; see DemoVideoFrames.kt),
speaks the lines, lays the frames out to fit the speech, draws the captions, and writes:

- demo.mp4: 1280x800 (the tablet's 16:10), 30 fps, H.264 + AAC, +faststart
- demo-preview.gif: the first request only, 640x400, looping, for the README

Voices, both public domain (docs/TESTING.md, "The demo video"), both through sherpa-onnx as in the app:
- the tablet's answers: Piper Cori (en_GB, medium), the very files the APK bundles
- the person: Piper Norman (en_US, medium), from rhasspy/piper-voices on Hugging Face, pinned and checked by SHA-256
"""
import argparse
import hashlib
import os
import subprocess
import sys
import tempfile
import urllib.request
import wave

import numpy as np
from PIL import Image, ImageDraw, ImageFont

W, H = 1280, 800
FPS = 30
RATE = 22050
GIF_SECONDS = (10.0, 15.0)

# rhasspy/piper-voices at a fixed revision (repository licence MIT; Norman's MODEL_CARD: LibriVox, public domain).
NORMAN_REVISION = "7d1912925c997866f80a3948d2122926c87a6058"
NORMAN_BASE = f"https://huggingface.co/rhasspy/piper-voices/resolve/{NORMAN_REVISION}/en/en_US/norman/medium"
NORMAN_FILES = {
    "en_US-norman-medium.onnx": "b9739443232a80a59c7d18810dd856899bf16a7964725f5ab81ea49b1351cb71",
    "en_US-norman-medium.onnx.json": "6c2db7f558a4a8deb9fe822583c1c5105f6c4e834dd0f9de8ad17a888ee9fe1d",
    "MODEL_CARD": None,
}

# Peak levels in the mix: the answers a little louder than the person, the tone quiet.
PEAK = {"assistant": 0.62, "person": 0.5, "tone": 0.22}

FONTS = [
    "/System/Library/Fonts/Helvetica.ttc",
    "/System/Library/Fonts/Supplemental/Arial.ttf",
    "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
    "/usr/share/fonts/TTF/DejaVuSans.ttf",
]


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def fetch_norman(folder):
    os.makedirs(folder, exist_ok=True)
    for name, digest in NORMAN_FILES.items():
        path = os.path.join(folder, name)
        if os.path.exists(path) and (digest is None or sha256(path) == digest):
            continue
        print(f"Downloading {name} from rhasspy/piper-voices")
        tmp = path + ".part"
        urllib.request.urlretrieve(f"{NORMAN_BASE}/{name}", tmp)
        if digest is not None and sha256(tmp) != digest:
            os.remove(tmp)
            sys.exit(f"{name}: SHA-256 does not match the pinned one")
        os.replace(tmp, path)
    card = open(os.path.join(folder, "MODEL_CARD"), encoding="utf-8").read()
    if "public domain" not in card.lower():
        sys.exit("Norman's model card no longer says public domain; check its licence before using it")


def sherpa_norman(folder):
    """
    Norman as sherpa-onnx reads a Piper voice: the model with its metadata, and tokens.txt from its phoneme map. This
    is what sherpa-onnx's own conversion of Piper voices does (scripts/piper/add_meta_data.py there); the weights are
    unchanged. Written once, next to the download.
    """
    import json

    import onnx

    out = os.path.join(folder, "sherpa")
    model = os.path.join(out, "en_US-norman-medium.onnx")
    if os.path.exists(model):
        return out
    os.makedirs(out, exist_ok=True)
    config = json.load(open(os.path.join(folder, "en_US-norman-medium.onnx.json"), encoding="utf-8"))
    with open(os.path.join(out, "tokens.txt"), "w", encoding="utf-8") as f:
        for symbol, ids in config["phoneme_id_map"].items():
            f.write(f"{symbol} {ids[0]}\n")
    m = onnx.load(os.path.join(folder, "en_US-norman-medium.onnx"))
    meta = {
        "model_type": "vits", "comment": "piper", "language": config["language"]["name_english"],
        "voice": config["espeak"]["voice"], "has_espeak": 1, "n_speakers": config["num_speakers"],
        "sample_rate": config["audio"]["sample_rate"],
    }
    for key, value in meta.items():
        p = m.metadata_props.add()
        p.key, p.value = key, str(value)
    onnx.save(m, model + ".part")
    os.replace(model + ".part", model)
    return out


class Voices:
    def __init__(self, cori_dir, norman_dir):
        import sherpa_onnx

        card = open(os.path.join(cori_dir, "MODEL_CARD"), encoding="utf-8").read()
        if "public domain" not in card.lower():
            sys.exit("Cori's model card no longer says public domain; check its licence before using it")
        espeak = os.path.join(cori_dir, "espeak-ng-data")

        def load(model, tokens):
            # As Speaker.loadVits builds it; both voices share the espeak-ng data bundled with Cori.
            return sherpa_onnx.OfflineTts(
                sherpa_onnx.OfflineTtsConfig(
                    model=sherpa_onnx.OfflineTtsModelConfig(
                        vits=sherpa_onnx.OfflineTtsVitsModelConfig(model=model, tokens=tokens, data_dir=espeak),
                        num_threads=2,
                    ),
                )
            )

        onnx = [f for f in os.listdir(cori_dir) if f.endswith(".onnx")][0]
        self.cori = load(os.path.join(cori_dir, onnx), os.path.join(cori_dir, "tokens.txt"))
        norman = sherpa_norman(norman_dir)
        self.norman = load(os.path.join(norman, "en_US-norman-medium.onnx"), os.path.join(norman, "tokens.txt"))

    def say(self, voice, text):
        if voice == "tone":
            return tone()
        # Spoken at the default speed (1.0), as the app speaks.
        audio = (self.cori if voice == "assistant" else self.norman).generate(text, sid=0, speed=1.0)
        samples, rate = np.array(audio.samples, dtype=np.float32), audio.sample_rate
        if voice == "person":
            # A breath before speaking, so the words don't start on the cut.
            samples = np.concatenate([np.zeros(int(rate * 0.15), dtype=np.float32), samples])
        if rate != RATE:
            samples = np.interp(np.arange(0, len(samples), rate / RATE), np.arange(len(samples)), samples).astype(np.float32)
        return samples / max(1e-6, float(np.abs(samples).max())) * PEAK[voice]


def tone():
    """The listening tone: Android's TONE_PROP_BEEP (400 + 1200 Hz) for 120 ms, as Speaker.cue plays it."""
    t = np.arange(int(RATE * 0.12)) / RATE
    s = np.sin(2 * np.pi * 400 * t) + np.sin(2 * np.pi * 1200 * t)
    ramp = np.minimum(1, np.minimum(t, t[-1] - t) / 0.006)
    s = s * ramp
    return (s / np.abs(s).max() * PEAK["tone"]).astype(np.float32)


def silent(voice, text):
    """Captions only: as long as the line would take to say, at about 2.8 words a second."""
    seconds = 0.12 if voice == "tone" else 0.5 + len(text.split()) / 2.8
    return np.zeros(int(RATE * seconds), dtype=np.float32)


def read_manifest(frames):
    rows = []
    with open(os.path.join(frames, "frames.tsv"), encoding="utf-8") as f:
        for line in f:
            line = line.rstrip("\n")
            if not line:
                continue
            file, ms, xfade, wait, caption, voice, say = (line.split("\t") + [""] * 7)[:7]
            rows.append(dict(file=file, ms=int(ms), xfade=int(xfade), wait=wait == "1", caption=caption, voice=voice, say=say))
    return rows


def font(size):
    for path in FONTS:
        if os.path.exists(path):
            return ImageFont.truetype(path, size)
    return ImageFont.load_default(size)


def wrap(draw, text, face, width):
    lines, line = [], ""
    for word in text.split():
        test = f"{line} {word}".strip()
        if line and draw.textlength(test, font=face) > width:
            lines.append(line)
            line = word
        else:
            line = test
    return lines + [line] if line else lines


def caption_layer(text):
    """A dark rounded label in the top left, where the screens shown have least to read."""
    layer = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    if not text:
        return layer
    draw = ImageDraw.Draw(layer)
    face = font(28)
    lines = wrap(draw, text, face, 620)
    line_h = 36
    width = max(draw.textlength(l, font=face) for l in lines)
    x, y, px, py = 20, 12, 18, 9
    draw.rounded_rectangle((x, y, x + width + 2 * px, y + len(lines) * line_h + 2 * py - 6), radius=18, fill=(16, 22, 32, 214))
    for i, l in enumerate(lines):
        draw.text((x + px, y + py + i * line_h), l, font=face, fill=(255, 255, 255, 255))
    return layer


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--frames", required=True)
    ap.add_argument("--cori", required=True, help="the bundled Cori folder (app/build/speechModels/models/...)")
    ap.add_argument("--norman", required=True, help="where to keep the Norman voice")
    ap.add_argument("--work", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--no-audio", action="store_true")
    args = ap.parse_args()

    rows = read_manifest(args.frames)
    os.makedirs(args.work, exist_ok=True)
    os.makedirs(args.out, exist_ok=True)

    if args.no_audio:
        speak = silent
    else:
        fetch_norman(args.norman)
        speak = Voices(args.cori, args.norman).say

    # Lay the frames out: a frame that waits is held until what was said before it has been said.
    t, audio_end, clips = 0.0, 0.0, []
    caption = ""
    for r in rows:
        r["start"] = t
        if r["voice"]:
            clip = speak(r["voice"], r["say"])
            clips.append((t, clip))
            audio_end = max(audio_end, t + len(clip) / RATE)
        d = r["ms"] / 1000
        if r["wait"]:
            d = max(d, audio_end - t + 0.35)
        r["dur"] = d
        t += d
        if r["caption"]:
            caption = "" if r["caption"] == "-" else r["caption"]
        r["cap"] = caption
    total = t

    mix = np.zeros(int(total * RATE) + RATE, dtype=np.float32)
    for start, clip in clips:
        i = int(start * RATE)
        mix[i:i + len(clip)] += clip[: len(mix) - i]
    mix = np.clip(mix, -1, 1)
    wav = os.path.join(args.work, "demo.wav")
    with wave.open(wav, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(RATE)
        w.writeframes((mix * 32767).astype("<i2").tobytes())

    # The frames, scaled from the tests' 1920x1200 to 1280x800, and the captions over them.
    images, layers = {}, {}

    def image(i):
        if i not in images:
            images[i] = np.asarray(Image.open(os.path.join(args.frames, rows[i]["file"])).convert("RGB").resize((W, H), Image.LANCZOS), dtype=np.float32)
            images.pop(i - 3, None)
        return images[i]

    def layer(text):
        if text not in layers:
            a = np.asarray(caption_layer(text), dtype=np.float32)
            layers[text] = (a[..., :3], a[..., 3:4] / 255)
        return layers[text]

    mp4 = os.path.join(args.out, "demo.mp4")
    sound = ["-an"] if args.no_audio else ["-c:a", "aac", "-b:a", "96k", "-ac", "1", "-shortest"]
    ffmpeg = subprocess.Popen(
        ["ffmpeg", "-y", "-loglevel", "error", "-f", "rawvideo", "-pix_fmt", "rgb24", "-s", f"{W}x{H}", "-r", str(FPS), "-i", "-"]
        + ([] if args.no_audio else ["-i", wav])
        + ["-c:v", "libx264", "-preset", "slow", "-crf", "22", "-tune", "animation", "-pix_fmt", "yuv420p"]
        + sound
        + ["-movflags", "+faststart", mp4],
        stdin=subprocess.PIPE,
    )
    i, last_key, last = 0, None, None
    for k in range(int(round(total * FPS))):
        now = k / FPS
        while i + 1 < len(rows) and rows[i + 1]["start"] <= now + 1e-9:
            i += 1
        r = rows[i]
        into = now - r["start"]
        blend = min(1.0, into / (r["xfade"] / 1000)) if r["xfade"] and i > 0 else 1.0
        cap_in = min(1.0, into / 0.2) if r["cap"] and (i == 0 or rows[i - 1]["cap"] != r["cap"]) else 1.0
        key = (i, round(blend, 3), r["cap"], round(cap_in, 3))
        if key != last_key:
            frame = image(i) if blend >= 1 else image(i - 1) * (1 - blend) + image(i) * blend
            if r["cap"]:
                rgb, alpha = layer(r["cap"])
                frame = frame * (1 - alpha * cap_in) + rgb * alpha * cap_in
            last, last_key = np.clip(frame + 0.5, 0, 255).astype(np.uint8).tobytes(), key
        ffmpeg.stdin.write(last)
    ffmpeg.stdin.close()
    if ffmpeg.wait() != 0:
        sys.exit("ffmpeg failed")

    # The preview: from the start to the end of the first answer, without sound.
    first = next(n for n, r in enumerate(rows) if r["voice"] == "assistant")
    held = next(n for n in range(first, len(rows)) if rows[n]["wait"])
    seconds = min(max(rows[held]["start"] + rows[held]["dur"], GIF_SECONDS[0]), GIF_SECONDS[1])
    gif = os.path.join(args.out, "demo-preview.gif")
    subprocess.run(
        [
            "ffmpeg", "-y", "-loglevel", "error", "-t", f"{seconds:.2f}", "-i", mp4,
            "-vf", "fps=10,scale=640:-1:flags=lanczos,split[a][b];[a]palettegen=max_colors=96:stats_mode=diff[p];"
            "[b][p]paletteuse=dither=bayer:bayer_scale=4:diff_mode=rectangle",
            "-loop", "0", gif,
        ],
        check=True,
    )

    print(f"{mp4}: {total:.1f} s, {os.path.getsize(mp4) / 1e6:.2f} MB")
    print(f"{gif}: {seconds:.1f} s, {os.path.getsize(gif) / 1e6:.2f} MB")
    for r in rows:
        if r["voice"] in ("person", "assistant"):
            print(f"  {r['start']:5.1f} s  {r['voice']:9}  {r['say']}")


if __name__ == "__main__":
    main()
