#!/usr/bin/env python3
"""Procedural soundtrack + SFX generator for InkBrain.

Everything is synthesized from scratch (no external samples), so the game
ships with a fully original, royalty-free soundtrack and a tiny download size.
Run:  python3 tools/gen_audio.py
"""
import math
import os
import struct
import wave

import numpy as np

SR = 44100
OUT = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
                   "app", "src", "main", "assets", "audio")
os.makedirs(OUT, exist_ok=True)
rng = np.random.default_rng(7)


# ---------------------------------------------------------------- helpers
def note_hz(n):
    """MIDI note -> Hz."""
    return 440.0 * (2.0 ** ((n - 69) / 12.0))


def env(n, attack, decay, curve=4.0):
    a = int(max(1, attack * SR))
    d = max(1, n - a)
    t = np.linspace(0, 1, d, endpoint=False)
    e = np.exp(-curve * t)
    return np.concatenate([np.linspace(0, 1, a, endpoint=False), e])


def adsr(n, a, d, s, r):
    a_n, d_n, r_n = int(a * SR), int(d * SR), int(r * SR)
    s_n = max(1, n - a_n - d_n - r_n)
    parts = [
        np.linspace(0, 1, max(1, a_n), endpoint=False),
        np.linspace(1, s, max(1, d_n), endpoint=False),
        np.full(s_n, s),
        np.linspace(s, 0, max(1, r_n), endpoint=False),
    ]
    out = np.concatenate(parts)
    if len(out) < n:
        out = np.pad(out, (0, n - len(out)))
    return out[:n]


def sine(freq, n, phase=0.0):
    t = np.arange(n) / SR
    return np.sin(2 * np.pi * freq * t + phase)


def saw(freq, n, phase=0.0):
    t = np.arange(n) / SR
    return 2.0 * ((freq * t + phase / (2 * np.pi)) % 1.0) - 1.0


def triangle(freq, n, phase=0.0):
    t = np.arange(n) / SR
    return 2.0 * np.abs(2.0 * ((freq * t + phase / (2 * np.pi)) % 1.0) - 1.0) - 1.0


def lowpass(x, cutoff, taps=63):
    if cutoff >= SR / 2:
        return x
    k = np.arange(taps) - (taps - 1) / 2
    fc = cutoff / SR
    h = np.sinc(2 * fc * k) * np.hamming(taps)
    h /= h.sum()
    return np.convolve(x, h, mode="same")


def highpass(x, cutoff, taps=63):
    return x - lowpass(x, cutoff, taps)


def soft_clip(x, drive=1.0):
    return np.tanh(x * drive) / np.tanh(drive)


def comb(x, delay_s, feedback, damp=0.3):
    d = int(delay_s * SR)
    y = np.zeros_like(x)
    z = 0.0
    for i in range(len(x)):
        acc = x[i] + (z * feedback if i >= d else 0.0)
        z = acc
        y[i] = acc
    return y


def reverb(x, wet=0.28, size=1.0):
    """Cheap Schroeder-ish reverb (comb + allpass), mono in -> stereo out."""
    combs = [comb(x, t * size, 0.76) for t in (0.0297, 0.0371, 0.0411, 0.0437)]
    y = sum(combs) / len(combs)
    for t in (0.005, 0.0017):
        d = int(t * SR)
        y = y + 0.5 * np.concatenate([np.zeros(d), y[:-d]]) if d else y
    y = lowpass(y, 4200)
    y /= (np.max(np.abs(y)) + 1e-9)
    out = np.stack([x * (1 - wet) + y * wet, x * (1 - wet) + np.roll(y, 311) * wet])
    return out


def write_wav(path, data, stereo=False):
    data = np.clip(data, -1, 1)
    if data.ndim == 1:
        pcm = (data * 32767).astype("<i2")
        ch = 1
    else:
        pcm = (data.T.reshape(-1) * 32767).astype("<i2")
        ch = data.shape[0]
    with wave.open(path, "wb") as w:
        w.setnchannels(ch)
        w.setsampwidth(2)
        w.setframerate(SR)
        w.writeframes(pcm.tobytes())
    return os.path.getsize(path)


def write_ogg(path, data, quality=4):
    """Write OGG/Vorbis. libsndfile's Vorbis encoder is broken in some wheels,
    so we render a temporary WAV and encode it with the bundled ffmpeg."""
    import subprocess
    import tempfile
    import imageio_ffmpeg

    tmp = tempfile.NamedTemporaryFile(suffix=".wav", delete=False)
    tmp.close()
    write_wav(tmp.name, data)
    subprocess.run(
        [imageio_ffmpeg.get_ffmpeg_exe(), "-y", "-loglevel", "error",
         "-i", tmp.name, "-c:a", "libvorbis", "-q:a", str(quality), path],
        check=True,
    )
    os.unlink(tmp.name)
    return os.path.getsize(path)


# ---------------------------------------------------------------- music
CHORDS = {
    "Am": [57, 60, 64],
    "F":  [53, 57, 60],
    "C":  [48, 55, 64],
    "G":  [55, 59, 62],
}
PROG = ["Am", "F", "C", "G"]


def pluck(freq, dur, bright=0.5):
    n = int(dur * SR)
    t = np.arange(n) / SR
    body = sine(freq, n) * np.exp(-3.0 * t)
    body += 0.45 * sine(freq * 2, n) * np.exp(-5.0 * t) * bright
    body += 0.22 * sine(freq * 3, n) * np.exp(-7.0 * t) * bright
    body += 0.10 * sine(freq * 4.01, n) * np.exp(-9.0 * t)
    click = rng.normal(0, 1, n) * np.exp(-90.0 * t) * 0.10
    return (body + lowpass(click, 6000)) * env(n, 0.004, 2.0)[::-1][::-1]


def bell(freq, dur):
    n = int(dur * SR)
    t = np.arange(n) / SR
    out = np.zeros(n)
    for ratio, amp, dec in ((1.0, 1.0, 2.2), (2.76, 0.42, 3.4), (5.4, 0.18, 5.2), (8.9, 0.08, 7.0)):
        out += amp * np.sin(2 * np.pi * freq * ratio * t) * np.exp(-dec * t)
    return out * 0.6


def make_music(seed=1, bpm=84, bars=16, mood="calm"):
    r = np.random.default_rng(seed)
    beat = 60.0 / bpm
    bar_len = 4 * beat
    total = int(bars * bar_len * SR)
    buf = np.zeros(total + SR * 6)  # extra tail, wrapped for an endless loop

    def add(sig, start_s, gain=1.0, pan=0.0):
        i = int(start_s * SR)
        if i >= len(buf):
            return
        seg = sig[: len(buf) - i]
        buf[i:i + len(seg)] += seg * gain
        # simple equal-power pan into the stereo image later
        pans[i:i + len(seg)] += seg * gain * pan

    pans = np.zeros_like(buf)

    # --- pads
    for b in range(bars):
        name = PROG[b % len(PROG)]
        t0 = b * bar_len
        for idx, midi in enumerate(CHORDS[name]):
            f = note_hz(midi + 12)
            dur = bar_len * 1.05
            n = int(dur * SR)
            v = (triangle(f, n) * 0.5 + sine(f, n) * 0.5 + sine(f * 1.003, n) * 0.4)
            v *= adsr(n, 1.1, 0.6, 0.55, 1.4) * 0.085
            v = lowpass(v, 1400 + 120 * idx)
            add(v, t0, 1.0, pan=-0.25 + 0.25 * idx)

    # --- bass
    for b in range(bars):
        name = PROG[b % len(PROG)]
        t0 = b * bar_len
        root = CHORDS[name][0] - 12
        n = int(bar_len * 0.9 * SR)
        v = sine(note_hz(root), n) * 0.8 + sine(note_hz(root) * 2, n) * 0.15
        v *= adsr(n, 0.02, 0.5, 0.35, 0.5) * 0.16
        add(lowpass(v, 320), t0)

    # --- melody (A minor pentatonic)
    scale = [69, 72, 74, 76, 79, 81, 84]
    for b in range(bars):
        for step in range(8):
            if r.random() > (0.42 if mood == "calm" else 0.58):
                continue
            t0 = b * bar_len + step * beat / 2
            midi = int(r.choice(scale))
            dur = beat * (1.0 if r.random() > 0.35 else 0.5)
            v = pluck(note_hz(midi), dur, bright=0.6) * 0.13
            add(v, t0, 1.0, pan=float(r.uniform(-0.4, 0.4)))
            # gentle echo
            add(v * 0.30, t0 + beat * 0.75, 1.0, pan=-0.5)

    # --- sparkles
    for _ in range(bars * 2):
        t0 = float(r.uniform(0, bars * bar_len * 0.98))
        midi = int(r.choice([84, 88, 91, 93, 96]))
        add(bell(note_hz(midi), 2.2) * 0.045, t0, 1.0, pan=float(r.uniform(-0.6, 0.6)))

    # --- soft pulse
    for b in range(bars):
        for k in (0, 2):
            t0 = b * bar_len + k * beat
            n = int(0.24 * SR)
            t = np.arange(n) / SR
            kick = np.sin(2 * np.pi * (95 * np.exp(-16 * t) + 42) * t) * np.exp(-13 * t)
            add(kick * 0.30, t0)
        for k in range(8):
            t0 = b * bar_len + k * beat / 2
            n = int(0.045 * SR)
            sh = rng.normal(0, 1, n) * np.exp(-70 * np.arange(n) / SR)
            add(lowpass(sh, 9000) * (0.030 if k % 2 else 0.017), t0, 1.0, pan=0.35)

    # wrap the tail so the loop is seamless
    body = buf[:total].copy()
    tail = buf[total:]
    body[: len(tail)] += tail
    pans = pans[:total]
    body = body + pans * 0.0

    mix = np.stack([body + pans * 0.6, body - pans * 0.6])
    mix = np.stack([lowpass(mix[0], 12000), lowpass(mix[1], 12000)])
    mix = soft_clip(mix * 1.15, 1.0)
    mix *= 0.72 / (np.max(np.abs(mix)) + 1e-9)
    return mix


# ---------------------------------------------------------------- sfx
def sfx_draw():
    n = int(0.22 * SR)
    t = np.arange(n) / SR
    noise = rng.normal(0, 1, n) * np.exp(-14 * t)
    tone = sine(420, n) * np.exp(-20 * t) * 0.3
    return lowpass(noise * 0.5 + tone, 5200) * 0.5


def sfx_solidify():
    n = int(0.34 * SR)
    t = np.arange(n) / SR
    f = 620 * np.exp(-9 * t) + 90
    body = np.sin(2 * np.pi * np.cumsum(f) / SR) * np.exp(-9 * t)
    click = lowpass(rng.normal(0, 1, n), 3500) * np.exp(-60 * t) * 0.5
    return soft_clip(body * 0.7 + click, 1.4) * 0.55


def sfx_thud(pitch=1.0, hard=False):
    n = int((0.30 if hard else 0.22) * SR)
    t = np.arange(n) / SR
    f0 = (150 if hard else 110) * pitch
    f = f0 * np.exp(-11 * t) + 48
    body = np.sin(2 * np.pi * np.cumsum(f) / SR) * np.exp(-(14 if hard else 20) * t)
    noise = lowpass(rng.normal(0, 1, n), 1200) * np.exp(-35 * t) * (0.55 if hard else 0.3)
    return soft_clip((body + noise) * 0.85, 1.2) * 0.6


def sfx_glass():
    n = int(0.55 * SR)
    t = np.arange(n) / SR
    out = np.zeros(n)
    for f, a, d in ((2100, 0.5, 9), (3100, 0.35, 11), (4400, 0.25, 13), (5800, 0.18, 16)):
        out += a * np.sin(2 * np.pi * f * t + rng.uniform(0, 6)) * np.exp(-d * t)
    out += highpass(rng.normal(0, 1, n), 2500) * np.exp(-22 * t) * 0.5
    return out * 0.45


def sfx_star():
    n = int(0.5 * SR)
    out = np.zeros(n)
    for i, midi in enumerate((84, 88, 91)):
        add = bell(note_hz(midi), 0.5) * 0.4
        i0 = int(i * 0.055 * SR)
        out[i0:i0 + min(len(add), n - i0)] += add[: n - i0]
    return out * 0.55


def sfx_win():
    seq = [(72, 0.0), (76, 0.11), (79, 0.22), (84, 0.34)]
    n = int(1.5 * SR)
    out = np.zeros(n)
    for midi, t0 in seq:
        b = bell(note_hz(midi), 1.4) * 0.42
        pl = pluck(note_hz(midi + 12), 0.5) * 0.10
        m = max(len(b), len(pl))
        v = np.pad(b, (0, m - len(b))) + np.pad(pl, (0, m - len(pl)))
        i = int(t0 * SR)
        out[i:i + min(len(v), n - i)] += v[: n - i]
    return out * 0.6


def sfx_fail():
    n = int(0.6 * SR)
    t = np.arange(n) / SR
    f = 380 * np.exp(-3.2 * t) + 90
    v = np.sin(2 * np.pi * np.cumsum(f) / SR) * np.exp(-4.2 * t)
    v += lowpass(rng.normal(0, 1, n), 1800) * np.exp(-9 * t) * 0.12
    return soft_clip(v, 1.1) * 0.4


def sfx_tap():
    n = int(0.09 * SR)
    t = np.arange(n) / SR
    v = np.sin(2 * np.pi * 880 * t) * np.exp(-60 * t)
    v += lowpass(rng.normal(0, 1, n), 6000) * np.exp(-80 * t) * 0.4
    return v * 0.35


def sfx_pop():
    n = int(0.16 * SR)
    t = np.arange(n) / SR
    v = np.sin(2 * np.pi * (900 * np.exp(-35 * t) + 220) * t) * np.exp(-28 * t)
    v += rng.normal(0, 1, n) * np.exp(-120 * t) * 0.4
    return v * 0.5


def sfx_blocked():
    n = int(0.2 * SR)
    t = np.arange(n) / SR
    v = np.sin(2 * np.pi * 190 * t) * np.exp(-16 * t) * 0.6
    v += np.sin(2 * np.pi * 287 * t) * np.exp(-22 * t) * 0.3
    return soft_clip(v, 1.6) * 0.4


def main():
    files = {}
    files["music_menu.ogg"] = write_ogg(os.path.join(OUT, "music_menu.ogg"),
                                        make_music(seed=3, bpm=76, bars=16, mood="calm"))
    files["music_game.ogg"] = write_ogg(os.path.join(OUT, "music_game.ogg"),
                                        make_music(seed=11, bpm=92, bars=16, mood="playful"))
    wavs = {
        "sfx_draw.wav": sfx_draw(),
        "sfx_solidify.wav": sfx_solidify(),
        "sfx_hit_soft.wav": sfx_thud(1.0),
        "sfx_hit_hard.wav": sfx_thud(0.8, hard=True),
        "sfx_glass.wav": sfx_glass(),
        "sfx_star.wav": sfx_star(),
        "sfx_win.wav": sfx_win(),
        "sfx_fail.wav": sfx_fail(),
        "sfx_tap.wav": sfx_tap(),
        "sfx_pop.wav": sfx_pop(),
        "sfx_blocked.wav": sfx_blocked(),
    }
    for name, data in wavs.items():
        files[name] = write_wav(os.path.join(OUT, name), np.clip(data, -1, 1))

    total = sum(files.values())
    for k, v in sorted(files.items()):
        print(f"  {k:24s} {v/1024:8.1f} KB")
    print(f"audio total: {total/1024/1024:.2f} MB")


if __name__ == "__main__":
    main()
