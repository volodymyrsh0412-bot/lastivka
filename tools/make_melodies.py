#!/usr/bin/env python3
"""11.7: власні мелодії Ластівки (дзвінки, повідомлення, групи, канали). Усе вигадано й синтезовано цим скриптом, чужих записів немає.
Запуск: python3 tools/make_melodies.py (потрібен numpy) → android/app/src/main/res/raw/mel_*.wav, WAV 16 біт моно, у APK без стиснення."""
import os, wave
import numpy as np

R = 22050
OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "android", "app", "src", "main", "res", "raw")
rng = np.random.default_rng(7)
N = {"C": 0, "C#": 1, "D": 2, "D#": 3, "E": 4, "F": 5, "F#": 6, "G": 7, "G#": 8, "A": 9, "A#": 10, "B": 11}


def hz(n):
    return 440.0 * 2 ** ((N[n[:-1]] + (int(n[-1]) + 1) * 12 - 69) / 12)


def tt(d):
    return np.arange(int(d * R)) / R


def fade(x, a=0.004, r=0.02):
    n = len(x); i = np.arange(n) / R
    return x * np.minimum(1, i / a) * np.minimum(1, (n / R - i) / r)


def bell(f, d=1.6, bright=1.0):
    t = tt(d)
    x = sum(a * np.sin(2 * np.pi * f * m * t) * np.exp(-t * k) for m, a, k in ((1, 1, 3.0), (2.0, .5 * bright, 4.5), (2.76, .35 * bright, 6), (5.4, .15 * bright, 10)) if f * m < R * .45)
    return fade(x)


def box(f, d=1.2):
    t = tt(d); return fade(np.sin(2 * np.pi * f * t) * np.exp(-t * 4) + .35 * np.sin(2 * np.pi * f * 3 * t) * np.exp(-t * 9) + .1 * np.sin(2 * np.pi * f * 6.1 * t) * np.exp(-t * 20), .002)


def marimba(f, d=.9):
    t = tt(d); return fade(np.sin(2 * np.pi * f * t) * np.exp(-t * 6) + .28 * np.sin(2 * np.pi * f * 3.93 * t) * np.exp(-t * 18), .002)


def pluck(f, d=1.4, damp=.996, soft=1):
    n = int(R / f); b = rng.uniform(-1, 1, n)
    for _ in range(soft): b = .5 * (b + np.roll(b, 1))
    out = np.empty(int(d * R)); m = len(out); i = 0
    while i < m:
        k = min(n, m - i); out[i:i + k] = b[:k]; i += n
        b = damp * .5 * (b + np.roll(b, 1))
    return fade(out, .002, .05)


def flute(f, d, slide=0.0):
    t = tt(d); vib = 1 + .006 * np.sin(2 * np.pi * 5.2 * t) * np.minimum(1, t / .25)
    fr = f * vib * (1 - slide * np.exp(-t * 30)); ph = 2 * np.pi * np.cumsum(fr) / R
    breath = np.convolve(rng.normal(0, 1, len(t)), np.ones(6) / 6, "same") * .05
    return fade((np.sin(ph) + .28 * np.sin(2 * ph) + .1 * np.sin(3 * ph) + breath), .03, .05)


def pad(f, d):
    t = tt(d); return fade(sum(np.sin(2 * np.pi * f * m * t + p) for m, p in ((1, 0), (1.004, 1), (.997, 2), (2.002, .5))) / 4, d * .25, d * .4)


def synth(f, d=.6):
    t = tt(d); return fade((np.sin(2 * np.pi * f * t) + .5 * np.sin(4 * np.pi * f * t) + .25 * np.sin(6 * np.pi * f * t)) * np.exp(-t * 5), .003)


def chirp(f0, f1, d, wob=0):
    t = tt(d); fr = f0 + (f1 - f0) * (t / d) ** .7 + wob * np.sin(2 * np.pi * 38 * t)
    return fade(np.sin(2 * np.pi * np.cumsum(fr) / R) * np.sin(np.pi * np.minimum(1, t / d)) ** .6, .004, .01)


def drop(f=900, d=.16):
    t = tt(d); return fade(np.sin(2 * np.pi * np.cumsum(f * (1 + .9 * t / d)) / R) * np.exp(-t * 22), .002)


class Mix:
    def __init__(s, d): s.x = np.zeros(int(d * R))
    def add(s, at, y, v=1.0):
        i = int(at * R); n = min(len(y), len(s.x) - i)
        if n > 0: s.x[i:i + n] += v * y[:n]
        return s
    def echo(s, d=.23, g=.28, times=3):
        y = s.x.copy()
        for k in range(1, times + 1):
            o = int(d * k * R); y[o:] += s.x[:-o] * g ** k
        s.x = y; return s


def save(name, x, rms, peak=.9, tail=.15):
    x = x - x.mean(); x = fade(x, .002, tail)
    loud = np.sqrt((x[np.abs(x) > np.abs(x).max() * .03] ** 2).mean())
    x = x * min(rms / loud, peak / np.abs(x).max())
    with wave.open(os.path.join(OUT, name + ".wav"), "wb") as w:
        w.setnchannels(1); w.setsampwidth(2); w.setframerate(R); w.writeframes((x * 32767).astype("<i2").tobytes())


def seq(m, ins, notes, step, t0=0.0, v=1.0, **kw):
    """notes: «A4 - C5:2 …»; «-» пауза, число після двокрапки — скільки кроків."""
    t = t0
    for w in notes.split():
        n, _, k = w.partition(":"); k = float(k or 1)
        if n != "-": m.add(t, ins(hz(n), **kw) if ins is not flute else flute(hz(n), k * step * .96, .03), v)
        t += k * step
    return t


def calls():
    D = 10.0
    m = Mix(D)                                                             # 1 Світанок
    for b, ch in enumerate(("C4 E4 G4 C5 E5 C5 G4 E4", "A3 C4 E4 A4 C5 A4 E4 C4", "F3 A3 C4 F4 A4 F4 C4 A3", "G3 B3 D4 G4 B4 D5 B4 G4")):
        seq(m, marimba, ch, .28, b * 2.35); m.add(b * 2.35, pad(hz(ch.split()[0]), 2.4), .35)
    save("mel_call_1", m.echo().x, .2)
    m = Mix(D)                                                             # 2 Сопілка в Карпатах
    seq(m, flute, "D5:2 F5 G#5 A5:3 G#5 F5 E5 D5:3 - A4 D5 E5 F5:2 G#5 A5 C6:2 A5 G#5 F5 E5 D5:4", .27)
    for k in range(4): m.add(k * 2.3, pad(hz("D3"), 2.6), .5); m.add(k * 2.3, pad(hz("A3"), 2.6), .3)
    save("mel_call_2", m.echo(.3, .3).x, .2)
    m = Mix(D)                                                             # 3 Музична скринька
    seq(m, box, "G5 E5 C5 E5 G5:2 A5 G5 F5 D5 B4 D5 F5:2 G5 F5 E5 G5 C6 B5 A5:2 F5 A5 G5 E5 D5 B4 C5:4", .3)
    seq(m, box, "C4:4 E4:4 G3:4 B3:4 C4:4 F4:4 G3:4 C4:4", .3, 0, .5)
    save("mel_call_3", m.echo(.18, .2).x, .2)
    m = Mix(D)                                                             # 4 Старий телефон
    for s in (0, 3.3, 6.6):
        for k in range(36): m.add(s + k * .052, bell(1180 if k % 2 else 1480, .35, .7), .6)
    save("mel_call_4", m.x, .18)
    m = Mix(D)                                                             # 5 Щебет ластівки
    for s in (0, 2.5, 5.0, 7.5):
        t = s
        for f0, f1, d, w in ((3200, 4300, .07, 0), (4300, 3300, .06, 0), (3400, 4600, .08, 0), (4200, 3600, .05, 0), (3600, 4700, .07, 0), (4500, 3000, .1, 120), (3100, 3900, .28, 420)):
            m.add(t, chirp(f0, f1, d, w)); t += d + .045
        m.add(s + 1.15, chirp(3000, 4200, .09)); m.add(s + 1.3, chirp(3000, 4200, .09)); m.add(s + 1.5, chirp(4400, 3200, .2, 300))
        for n, o in (("E4", 0), ("B4", .3), ("G4", .6), ("E5", .9), ("B4", 1.2), ("G4", 1.5)): m.add(s + o, marimba(hz(n)), .5)
    save("mel_call_5", m.echo(.21, .25).x, .19)
    m = Mix(D)                                                             # 6 Кобза
    for b, ch in enumerate(("A2 E3 A3 C4 E4 C4 A3 E3", "D3 A3 D4 F4 A4 F4 D4 A3", "E3 B3 E4 G#4 B4 G#4 E4 B3", "A2 E3 A3 C4 E4 A4 E4 C4")):
        seq(m, pluck, ch, .145, b * 2.4); seq(m, pluck, ch, .145, b * 2.4 + 1.18, .85)
    seq(m, pluck, "E5:2 D5 C5 B4:2 A4:2 F5:2 E5 D5 C5:2 D5:2 E5:2 D5 B4 G#4:2 B4:2 A4:6", .29, .0, .8)
    save("mel_call_6", m.echo(.16, .2).x, .2)
    m = Mix(D)                                                             # 7 Веселий танець
    mel = "A4 C5 E5 C5 A4 C5 E5 - G4 B4 D5 B4 G4 B4 D5 - F4 A4 C5 A4 E4 G#4 B4 D5 C5 B4 A4 G#4 A4:2 A4:2 "
    end = seq(m, pluck, mel * 2, .15, 0, 1)
    for k in range(int(end / .3)): m.add(k * .3, marimba(hz(("A2", "E3")[k % 2]), .3), .7); m.add(k * .3 + .15, fade(rng.normal(0, 1, 500) * np.exp(-np.arange(500) / 90)), .12)
    save("mel_call_7", m.echo(.11, .15).x, .2)
    m = Mix(D)                                                             # 8 Спокійна річка
    for k, (r, c) in enumerate((("F3", "A3 C4 E4"), ("D3", "A3 C4 F4"), ("A#2", "A#3 D4 F4"), ("C3", "G3 C4 E4"))):
        m.add(k * 2.4, pad(hz(r), 2.8), .9)
        for n in c.split(): m.add(k * 2.4, pad(hz(n), 2.8), .5)
    seq(m, bell, "C5 - A5 - G5 E5 - - A4 - F5 - E5 C5 - - D5 - F5 - A5 F5 - - G5 - E5 - C5 - - -", .3, 0, .5)
    save("mel_call_8", m.echo(.35, .35).x, .18)
    m = Mix(D)                                                             # 9 Місто
    for b, r in enumerate(("E3", "C3", "G3", "D3")):
        for k in range(8): m.add(b * 2.4 + k * .29, synth(hz(r), .25), .5)
    seq(m, synth, "B4 E5 G5 B5 - G5 E5 - C5 E5 G5 C6 - G5 E5 - B4 D5 G5 B5 - G5 D5 - A4 D5 F#5 A5 - F#5 D5 -", .3)
    save("mel_call_9", m.echo(.2, .32).x, .19)
    m = Mix(D)                                                             # 10 Краплі дощу
    sc = "C5 D5 E5 G5 A5 C6 D6 E6".split(); t = 0
    while t < 8.9:
        n = sc[int(rng.integers(0, 8))]; m.add(t, box(hz(n), 1.0), .9); m.add(t, drop(hz(n) * 1.2), .25); t += (.15, .15, .3, .3, .45)[int(rng.integers(0, 5))]
    for k, n in enumerate(("C3", "A3", "F3", "G3")): m.add(k * 2.4, pad(hz(n), 2.6), .5)
    save("mel_call_10", m.echo(.27, .35).x, .2)


def short():
    def one(name, d, parts, rms, echo=True):
        m = Mix(d)
        for at, y, v in parts: m.add(at, y, v)
        save(name, m.echo(.12, .22, 2).x if echo else m.x, rms)
    h = hz
    one("mel_msg_1", .5, [(0, drop(700, .18), 1), (.13, drop(1100, .18), .8)], .22)                                # Крапля
    one("mel_msg_2", .9, [(0, bell(h("E6"), .8), 1)], .2)                                                          # Кришталь
    one("mel_msg_3", .7, [(0, marimba(h("G4")), 1), (.13, marimba(h("C5")), 1)], .22)                              # Дві ноти
    one("mel_msg_4", .8, [(0, flute(h("A5"), .2, .04), 1), (.2, flute(h("D6"), .4, .04), 1)], .2)                  # Сопілка
    one("mel_msg_5", .8, [(k * .08, marimba(h(n)), 1) for k, n in enumerate("C5 E5 G5 C6".split())], .22)          # Ксилофон
    one("mel_msg_6", .6, [(0, chirp(3200, 4400, .08), 1), (.11, chirp(4300, 3300, .07), 1), (.2, chirp(3300, 4200, .2, 400), 1)], .18)  # Ластівка
    one("mel_msg_7", .9, [(0, pluck(h("A4"), .9), 1), (.07, pluck(h("E5"), .8), .9)], .2)                          # Струна
    one("mel_msg_8", .5, [(0, chirp(300, 900, .1), 1), (.14, chirp(400, 1300, .1), 1)], .24, False)                # Бульбашки
    one("mel_msg_9", 1.0, [(0, box(h(n)), 1) for n in "F4 A4 C5 E5".split()], .2)                                  # Акорд
    one("mel_msg_10", .7, [(k * .045, box(h(n), .5), .9) for k, n in enumerate("E6 D6 B5 A5 E6 B6".split())], .18)  # Іскра
    one("mel_grp_1", .4, [(0, marimba(h("C4"), .25), 1), (.12, marimba(h("C4"), .25), .7)], .13, False)            # Тихий стук
    one("mel_grp_2", .9, [(0, bell(h("G4"), .9, .4), 1)], .13)                                                     # М'який дзвін
    one("mel_grp_3", .4, [(0, marimba(h("E5"), .2), 1), (.09, marimba(h("B4"), .2), 1)], .13, False)               # Дощечка
    one("mel_grp_4", .8, [(0, pluck(h("D3"), .8, .99, 3), 1)], .14)                                                # Низька струна
    one("mel_grp_5", .4, [(0, drop(500, .15), 1), (.12, drop(500, .15), .8)], .13, False)                          # Дві краплі
    one("mel_chn_1", .5, [(0, pad(h("A4"), .5), 1)], .075, False)                                                  # Подих
    one("mel_chn_2", .5, [(0, box(h("C5"), .5), 1)], .075, False)                                                  # Тиха нота
    one("mel_chn_3", .6, [(0, pluck(h("G4"), .6, .985, 4), 1)], .08, False)                                        # Шепіт струни
    one("mel_chn_4", .9, [(0, bell(h("C6"), .9, .3), 1)], .065)                                                    # Далекий дзвін
    one("mel_chn_5", .4, [(0, chirp(1400, 900, .16), 1)], .07, False)                                              # Пір'їнка


if __name__ == "__main__":
    calls(); short()
