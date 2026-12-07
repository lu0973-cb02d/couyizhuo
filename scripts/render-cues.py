#!/usr/bin/env python3
"""Render the board's original PCM sound effects using the Python standard library."""

import argparse
import io
import math
import os
import random
import struct
import tempfile
import wave
from pathlib import Path

RATE = 44_100
PEAK = round(32_768 * 10 ** (-1 / 20))
RAW = Path(__file__).resolve().parents[1] / 'app/src/main/res/raw'
TAU = math.tau


def frames(ms):
    return round(RATE * ms / 1000)


def ease(x):
    x = min(1.0, max(0.0, x))
    return x * x * (3 - 2 * x)


def tone(hz, t):
    return math.sin(TAU * hz * t)


def low_pass(signal, hz):
    weight = -math.expm1(-TAU * hz / RATE)
    previous = 0.0
    for x in signal:
        previous += weight * (x - previous)
        yield previous


def band_noise(count, hz, q, seed):
    # A constant-peak band-pass gives the contact a surface rather than a white hiss.
    rng = random.Random(seed)
    omega = TAU * hz / RATE
    alpha = math.sin(omega) / (2 * q)
    b = alpha / (1 + alpha)
    a1 = -2 * math.cos(omega) / (1 + alpha)
    a2 = (1 - alpha) / (1 + alpha)
    x1 = x2 = y1 = y2 = 0.0
    for _ in range(count):
        x = rng.uniform(-1, 1)
        y = b * (x - x2) - a1 * y1 - a2 * y2
        yield y
        x2, x1, y2, y1 = x1, x, y1, y


def stone(opponent=False):
    rng = random.Random(117 if opponent else 83)
    modes = [(hz * rng.uniform(.96, 1.04), level * rng.uniform(.9, 1.1), decay,
              rng.uniform(0, .0015))
             for hz, level, decay in [(220, 1, .025), (330, .6, .035), (470, .4, .045)]]
    glass = 1400 if opponent else 1800
    contact = band_noise(frames(120), 2300 if opponent else 2500, 1.2, rng.getrandbits(32))
    signal = []
    for i, noise in enumerate(contact):
        t = i / RATE
        body = 0.0
        for hz, level, decay, delay in modes:
            age = max(0.0, t - delay)
            body += level * tone(hz, age) * math.exp(-age / decay)
        rim = (.20 if opponent else .25) * tone(glass, t) * math.exp(-t / .012)
        grain = .82 * noise * math.exp(-t / .003)
        signal.append(ease(t / .0005) * (body + rim + grain))
    return list(low_pass(signal, 6000))


def win_line(reduced=False):
    ms = 300 if reduced else 900
    peak = .056 if reduced else .600
    sweep = .4
    slide = math.log(4 / 3) / sweep
    signal = []
    for i in range(frames(ms)):
        t = i / RATE
        if reduced:
            envelope = ease(t / peak) * math.exp(-max(0, t - peak) / .075)
        elif t <= peak:
            # A long rise leaves the settling chord space at the 780-ms overlay cue.
            envelope = (t / peak) ** 1.4
        else:
            envelope = math.exp(-(t - peak) / .078)
        # The partials meet at the lighting apex. Each mode rings at its own pitch.
        body = sum(level * math.cos(TAU * hz * (t - peak))
                   for hz, level in ((523, 1), (784, .7), (1046, .5), (1568, .3)))
        pad = .24 * math.cos(TAU * 110 * (t - peak))
        glass = 0.0
        if not reduced:
            phase_time = math.expm1(slide * min(t, sweep)) / slide + max(0, t - sweep) * 4 / 3
            shimmer = tone(3150, phase_time) + .34 * tone(4140, phase_time)
            glass = .12 * shimmer * (1 + .10 * tone(8, t))
        signal.append(envelope * (body + pad + glass))
    return signal


def mallet(t, hz, decay=.071, brightness=.28):
    fundamental = tone(hz, t) * math.exp(-t / decay)
    partial = brightness * tone(hz * 2.005, t) * math.exp(-t / .032)
    felt = .034 * tone(hz * 3.72, t) * math.exp(-t / .010)
    return ease(t / .008) * (fundamental + partial + felt)


def phrase(ms, strikes, decay=.071, brightness=.28, together=False):
    signal = [0.0] * frames(ms)
    for k, (offset, hz, gain) in enumerate(strikes):
        end = ms if together or k + 1 == len(strikes) else strikes[k + 1][0] + 13
        first, last = frames(offset), min(len(signal), frames(end))
        for i in range(first, last):
            t = (i - first) / RATE
            damper = ease((last - 1 - i) / frames(14))
            signal[i] += gain * mallet(t, hz, decay, brightness) * damper
    return signal


def settle(quiet=False):
    signal = []
    for i in range(frames(280)):
        t = i / RATE
        body = tone(440, t) * math.exp(-t / .220)
        # A felted edge for a draw or resignation, with the same fundamental.
        upper = (.61 if quiet else .7) * tone(880, t) * math.exp(-t / (.115 if quiet else .170))
        signal.append(ease(t / .015) * ease((.280 - t) / .063) * (body + upper))
    return signal


def dropped():
    signal = []
    for i in range(frames(220)):
        t = i / RATE
        body = tone(330, t) + .78 * tone(333, t)
        edge = .18 * tone(660, t) * math.exp(-t / .048)
        envelope = ease(t / .011) * math.exp(-t / .135) * ease((.220 - t) / .038)
        signal.append(envelope * (body + edge))
    return signal


def dice():
    signal = [0.0] * frames(220)
    # Five diminishing contacts with shortening flight times as the die settles.
    contacts = [(0, 1, 705), (58, .71, 826), (104, .50, 653), (140, .33, 748), (167, .19, 695)]
    for k, (start, level, hz) in enumerate(contacts):
        first = frames(start)
        end = min(frames(46), len(signal) - first)
        for j, noise in enumerate(band_noise(end, 2070 + k * 90, 1.1, 830 + k)):
            t = j / RATE
            edge = .85 * noise * math.exp(-t / .0021)
            shell = (tone(hz, t) + .32 * tone(1.63 * hz, t)) * math.exp(-t / .0066)
            board = .34 * tone(347, t) * math.exp(-t / .013)
            signal[first + j] += level * ease(t / .00065) * ease((end - j - 1) / frames(5)) * (edge + shell + board)
    return list(low_pass(signal, 5200))


def membrane(count, hz, drop, settle, decay, seed, slap=.5):
    # A struck drum head: the pitch falls from the impact tension to its resting tone; the stick adds a short slap.
    signal = []
    phase = 0.0
    slap_noise = band_noise(count, 1600, .8, seed)
    for i, noise in enumerate(slap_noise):
        t = i / RATE
        phase += TAU * hz * (1 + drop * math.exp(-t / settle)) / RATE
        body = math.sin(phase) + .35 * math.sin(1.59 * phase) * math.exp(-t / (decay * .4))
        stick = slap * noise * math.exp(-t / .006)
        signal.append(ease(t / .0008) * (body * math.exp(-t / decay) + stick))
    return signal


def gong(count, hz, decay, bloom, seed):
    # Inharmonic partials; the upper ones swell after the strike, which is what makes a gong shimmer.
    rng = random.Random(seed)
    partials = [(1.0, 1.0, 1.0), (1.47, .55, .8), (2.09, .42, .55), (2.56, .30, .45),
                (3.17, .22, .35), (4.24, .14, .25), (5.40, .09, .18)]
    partials = [(r * rng.uniform(.995, 1.005), g, d, rng.uniform(0, TAU)) for r, g, d in partials]
    signal = []
    for i in range(count):
        t = i / RATE
        glide = 1 - .018 * (1 - math.exp(-t / .25))
        x = 0.0
        for k, (ratio, gain, life, offset) in enumerate(partials):
            swell = 1 if k < 2 else 1 - math.exp(-t / bloom) * .85
            x += gain * swell * math.sin(TAU * hz * ratio * glide * t + offset) * math.exp(-t / (decay * life))
        signal.append(ease(t / .003) * x)
    return signal


def cymbal(count, decay, seed):
    return [x * math.exp(-i / RATE / decay) for i, x in enumerate(band_noise(count, 5200, .55, seed))]


def small_gong(count, hz, decay):
    # A small gong: bright partials, the pitch snaps up on the strike and settles a little lower.
    partials = [(1, 1, 1), (1.52, .6, .7), (2.31, .45, .5), (3.07, .3, .35), (4.1, .2, .25)]
    out = []
    for i in range(count):
        t = i / RATE
        bend = 1 + .06 * math.exp(-t / .03) - .02 * (1 - math.exp(-t / .2))
        x = sum(g * math.sin(TAU * hz * r * bend * t) * math.exp(-t / (decay * d)) for r, g, d in partials)
        out.append(ease(t / .002) * x)
    return out

def mix(ms, *layers):
    signal = [0.0] * frames(ms)
    for offset, gain, layer in layers:
        start = frames(offset)
        for i, x in enumerate(layer[:len(signal) - start]):
            signal[start + i] += gain * x
    # Long natural tails are eased out over the last 120 ms rather than cut.
    tail = frames(120)
    for i in range(tail):
        signal[-1 - i] *= ease(i / tail)
    return signal


def call_capture():
    # 吃: a piece slammed down on the board, a wooden clack over a low thud.
    n = frames(420)
    wood = [sum(g * tone(hz, i / RATE) * math.exp(-i / RATE / d) for hz, g, d in ((820, 1, .028), (1270, .55, .018), (2140, .3, .010)))
            for i in range(n)]
    return mix(420, (0, .9, wood), (0, 1.0, membrane(n, 118, .6, .012, .075, 41, slap=.9)))


def call_check():
    # 将军: one small gong, bright and short, over a light tap; clearly apart from the big gong of 绝杀.
    n = frames(1000)
    return mix(1000, (0, 1.0, small_gong(n, 440, .55)), (0, .25, membrane(n, 110, .5, .01, .06, 96, slap=.6)))

def call_mate():
    # 绝杀: a drum stroke and a big gong.
    n = frames(1100)
    return mix(1100, (0, 1.0, membrane(n, 74, 1.0, .02, .28, 61)), (70, .9, gong(n, 196, .9, .12, 62)),
               (70, .25, cymbal(n, .5, 63)))


def call_stalemate():
    # 困毙: a soft, damped gong; the game stops rather than ends in triumph.
    n = frames(1100)
    return mix(1100, (0, .6, membrane(n, 66, .4, .03, .18, 71, slap=.15)), (40, 1.0, list(low_pass(gong(n, 147, .45, .3, 72), 1800))))


def cues():
    yield 'stone_tap', 120, stone()
    yield 'stone_opponent', 120, stone(opponent=True)
    yield 'win_line', 900, win_line()
    yield 'win_line_reduced', 300, win_line(reduced=True)
    yield 'table_finish', 280, settle()
    yield 'result_other', 280, settle(quiet=True)
    yield 'member_joined', 160, phrase(160, [(0, 392, 1), (76, 494, .86)])
    yield 'member_left', 180, phrase(180, [(0, 494, .88), (84, 392, 1)])
    yield 'member_dropped', 220, dropped()
    yield 'role_changed', 200, phrase(200, [(0, 349, 1), (87, 466, .94)], brightness=.33)
    yield 'round_started', 260, phrase(260, [(0, 330, .82), (104, 494, 1)], decay=.087)
    yield 'seat_requested', 300, phrase(300, [(0, 523.25, 1), (140, 784, .88)], decay=.083)
    yield 'seat_accepted', 220, phrase(220, [(0, 294, 1), (6, 440, .70)], decay=.099, together=True)
    yield 'seat_rejected', 220, phrase(220, [(0, 440, .94), (94, 370, 1)], brightness=.21)
    yield 'room_closed', 380, phrase(380, [(0, 494, .83), (85, 392, .91), (168, 294, 1)], decay=.150)
    yield 'scan_ok', 140, phrase(140, [(0, 587, .90), (63, 659, 1)], decay=.051)
    yield 'scan_invalid', 200, phrase(200, [(0, 494, .90), (90, 392, 1)], brightness=.15)
    yield 'ready_toggled', 90, phrase(90, [(0, 525, 1)], decay=.027, brightness=.17)
    yield 'dice_tap', 220, dice()
    yield 'call_capture', 420, call_capture()
    yield 'call_check', 1000, call_check()
    yield 'call_mate', 1100, call_mate()
    yield 'call_stalemate', 1100, call_stalemate()


def encode(name, ms, signal):
    if len(signal) != frames(ms):
        raise ValueError(f'{name} has the wrong duration')
    # Last sample and first sample meet digital silence. The outer mix sets event gain.
    fade = frames(5)
    for i in range(fade):
        signal[-1 - i] *= ease(i / (fade - 1))
    gain = PEAK / max(abs(x) for x in signal)
    pcm = [round(x * gain) for x in signal]
    if pcm[0] or pcm[-1] or max(map(abs, pcm)) != PEAK:
        raise ValueError(f'Unexpected boundary or headroom in {name}')
    rms = math.sqrt(sum(x * x for x in pcm) / len(pcm)) / 32768
    if not .015 < rms < .60:
        raise ValueError(f'Unexpected RMS in {name}: {rms:.4f}')
    if name == 'win_line':
        window = frames(20)
        energies = [sum(x * x for x in pcm[i:i + window]) for i in range(0, len(pcm), window)]
        crest_ms = max(range(len(energies)), key=energies.__getitem__) * 20 + 10
        if not 560 <= crest_ms <= 640:
            raise ValueError(f'Win-line energy crests at {crest_ms} ms')
    data = io.BytesIO()
    with wave.open(data, 'wb') as wav:
        wav.setparams((1, 2, RATE, len(pcm), 'NONE', 'not compressed'))
        wav.writeframes(struct.pack(f'<{len(pcm)}h', *pcm))
    return data.getvalue()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--check', action='store_true', help='verify the committed WAVs are reproducible')
    args = parser.parse_args()
    total = count = 0
    for name, ms, signal in cues():
        data = encode(name, ms, signal)
        dest = RAW / f'{name}.wav'
        if not dest.is_file() or dest.read_bytes() != data:
            if args.check:
                parser.exit(1, f'Missing or out of date: {dest}\n')
            RAW.mkdir(parents=True, exist_ok=True)
            with tempfile.NamedTemporaryFile(dir=RAW, delete=False) as staged:
                staged.write(data)
            os.chmod(staged.name, 0o644)
            os.replace(staged.name, dest)
        total += len(data)
        count += 1
    print(f'{count} cues, {total:,} bytes, mono PCM16 at {RATE:,} Hz, peak -1.00 dBFS')


if __name__ == '__main__':
    main()
