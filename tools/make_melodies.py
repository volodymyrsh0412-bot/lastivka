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


# ---------------------------------------------------------------- 12 (ніч), розділ 23: ще 30 мелодій
# Старі 30 робляться першими тим самим генератором rng, тож їхні файли не міняються (перевірка: tools/check_melodies.py).
# Нові — після них, зі своїм генератором, у тому самому дусі. Усі вигадані тут, чужих мелодій немає.

def kalimba(f, d=1.1):
    t = tt(d); return fade(np.sin(2 * np.pi * f * t) * np.exp(-t * 4.5) + .4 * np.sin(2 * np.pi * f * 5.02 * t) * np.exp(-t * 14) + .15 * np.sin(2 * np.pi * f * 7.9 * t) * np.exp(-t * 25), .002)


def glass(f, d=1.4):
    t = tt(d); return fade(sum(a * np.sin(2 * np.pi * f * m * t) * np.exp(-t * k) for m, a, k in ((1, 1, 2.2), (1.003, .6, 2.4), (3.01, .25, 5), (4.2, .12, 8)) if f * m < R * .45), .003)


def wind(d, v=1.0):
    n = rng.normal(0, 1, int(d * R)); n = np.convolve(n, np.ones(40) / 40, "same")
    t = tt(d); return fade(n * (.6 + .4 * np.sin(2 * np.pi * .3 * t)) * v, d * .3, d * .3)


def calls2():
    D = 10.0
    m = Mix(D)                                                             # 11 Ранкова кава
    mel = "G4 B4 D5 B4 C5 E5 G5 E5 A4 C5 E5 C5 D5 F#5 A5 F#5 "
    seq(m, marimba, mel * 2, .24)
    seq(m, pluck, "G2:4 C3:4 A2:4 D3:4 G2:4 C3:4 A2:4 D3:2 G2:2", .24, 0, .7)
    save("mel_call_11", m.echo(.12, .2).x, .2)
    m = Mix(D)                                                             # 12 Дзвіночки
    for s in (0, 2.4, 4.8, 7.2):
        seq(m, bell, "E6 B5 G#5 E5 - G#5 B5 E6", .14, s, .8)
        m.add(s, pad(hz("E3"), 2.5), .4); m.add(s + 1.2, glass(hz("B4"), 1.2), .5)
    save("mel_call_12", m.echo(.2, .25).x, .19)
    m = Mix(D)                                                             # 13 Степовий вітер
    m.add(0, wind(D, .4), 1)
    seq(m, flute, "E5:3 G5 A5:2 B5:4 - A5 G5 E5:2 D5:2 E5:6 - B4 D5 E5:3 G5 A5:2 G5:2 E5:5", .26)
    for k in range(4): m.add(k * 2.4, pad(hz(("E3", "C3", "D3", "E3")[k]), 2.7), .5)
    save("mel_call_13", m.echo(.32, .3).x, .19)
    m = Mix(D)                                                             # 14 Калімба
    pat = "C5 G4 E5 G4 D5 G4 A5 G4 C5 A4 E5 A4 G5 E5 D5 C5 "
    seq(m, kalimba, pat * 2, .18)
    for k, n in enumerate(("C3", "A2", "F2", "G2")): m.add(k * 2.4, pad(hz(n), 2.6), .45)
    save("mel_call_14", m.echo(.18, .28).x, .2)
    m = Mix(D)                                                             # 15 Вальс
    bars = (("D3", "F#4 A4"), ("A2", "E4 G4"), ("B2", "D4 F#4"), ("G2", "D4 G4"))
    for k in range(12):
        r, c = bars[k % 4]; t0 = k * .78
        m.add(t0, pluck(hz(r), .7), .8)
        for j in (1, 2):
            for n in c.split(): m.add(t0 + j * .26, box(hz(n), .35), .35)
    seq(m, marimba, "A5:3 F#5:2 D5 E5:3 C#5:3 D5:2 B4 F#5:3 A5:3 G5:2 F#5 E5:3 D5:3 - A5 B5 A5:2 F#5 D5:6", .26)
    save("mel_call_15", m.echo(.15, .18).x, .2)
    m = Mix(D)                                                             # 16 Зоряна ніч
    for k, (r, c) in enumerate((("D#3", "G3 A#3 D4"), ("C3", "G3 C4 D#4"), ("G#2", "G#3 C4 D#4"), ("A#2", "A#3 D4 F4"))):
        m.add(k * 2.4, pad(hz(r), 2.8), .8)
        for n in c.split(): m.add(k * 2.4, pad(hz(n), 2.8), .45)
    seq(m, glass, "G5 - A#5 - D6 - C6 A#5 - G5 - - D#5 - G5 - A#5 - G5 F5 - D#5 - - F5 - G5 - A#5 - - -", .3, 0, .6)
    save("mel_call_16", m.echo(.34, .33).x, .18)
    m = Mix(D)                                                             # 17 Ковзанка
    for s in (0, 2.5, 5.0, 7.5):
        m.add(s, chirp(600, 1500, .35), .6); m.add(s + .4, chirp(900, 1900, .3), .5)
        seq(m, marimba, "E5 G5 C6 G5 E5 C5 D5 E5", .2, s + .8, .9)
    save("mel_call_17", m.echo(.14, .22).x, .19)
    m = Mix(D)                                                             # 18 Дятел
    for s in (0, 3.3, 6.6):
        for k in range(10): m.add(s + k * .07, marimba(hz("A5"), .12), .6 * (1 - k * .05))
        seq(m, marimba, "E5 A5 C6 B5 A5 E5 G5 A5:3 - C6 B5 A5 G5 E5:3", .18, s + .9, 1)
        m.add(s + .9, pluck(hz("A2"), 1.4), .6)
    save("mel_call_18", m.echo(.1, .15).x, .2)
    m = Mix(D)                                                             # 19 Світлячки
    sc = "D6 E6 F#6 A6 B6 D7".split(); t = 0
    while t < 8.9:
        n = sc[int(rng.integers(0, 6))]; m.add(t, glass(hz(n), .9), .7); t += (.2, .2, .4, .6)[int(rng.integers(0, 4))]
    for k, n in enumerate(("D3", "B2", "G2", "A2")): m.add(k * 2.4, pad(hz(n), 2.7), .55)
    seq(m, kalimba, "D5:2 F#5:2 A5:4 G5:2 F#5:2 E5:4 D5:2 F#5:2 B5:4 A5:8", .3, 0, .6)
    save("mel_call_19", m.echo(.29, .34).x, .19)
    m = Mix(D)                                                             # 20 Дорога додому
    for b, ch in enumerate(("C3 G3 C4 E4 G4 E4 C4 G3", "A2 E3 A3 C4 E4 C4 A3 E3", "F2 C3 F3 A3 C4 A3 F3 C3", "G2 D3 G3 B3 D4 B3 G3 D3")):
        seq(m, pluck, ch, .3, b * 2.4, .6)
    seq(m, pluck, "E5:2 D5 C5 D5:2 E5:2 G5:3 E5 D5:2 C5:2 A4:2 C5:2 D5:3 E5 D5:2 C5:4", .3, .0, .6)
    for k, n in enumerate(("C3", "A2", "F2", "G2")): m.add(k * 2.4, pad(hz(n), 2.6), 1.2); m.add(k * 2.4, pad(hz(n) * 1.5, 2.6), .8)
    save("mel_call_20", m.echo(.2, .22).x, .2)


def short2():
    def one(name, d, parts, rms, echo=True):
        m = Mix(d)
        for at, y, v in parts: m.add(at, y, v)
        save(name, m.echo(.12, .22, 2).x if echo else m.x, rms)
    h = hz
    one("mel_msg_11", .6, [(0, marimba(h("D5"), .3), 1), (.12, marimba(h("A5"), .4), 1)], .22)                    # Крок
    one("mel_msg_12", .9, [(0, bell(h("G6"), .8, 1.2), 1)], .19)                                                  # Дзень
    one("mel_msg_13", .8, [(k * .1, kalimba(h(n), .6), 1) for k, n in enumerate("E5 G5 C6".split())], .22)       # Калімба
    one("mel_msg_14", .6, [(k * .06, flute(h(("C6", "D6")[k % 2]), .06, 0), 1) for k in range(6)], .19)          # Трель
    one("mel_msg_15", .6, [(0, drop(1300, .12), 1), (.1, box(h("A5"), .4), .8)], .22)                             # Кап
    one("mel_msg_16", .8, [(k * .07, box(h(n), .5), 1) for k, n in enumerate("C6 E6 G6".split())], .2)            # Світло
    one("mel_msg_17", .6, [(0, chirp(2600, 3900, .09), 1), (.15, chirp(2600, 3900, .09), 1)], .18)               # Пташка
    one("mel_msg_18", .4, [(0, synth(h("E5"), .12), 1), (.1, synth(h("B5"), .15), 1)], .22, False)               # Кліп
    one("mel_msg_19", .6, [(0, chirp(1200, 700, .12), 1), (.15, chirp(700, 1400, .18), 1)], .2)                  # Хвиля
    one("mel_msg_20", .9, [(0, glass(h("A6"), .8), 1), (.06, box(h("E6"), .5), .6)], .18)                         # Зірочка
    one("mel_grp_6", .5, [(0, pluck(h("E4"), .4, .99, 3), 1), (.1, pluck(h("B3"), .4, .99, 3), .8)], .13, False)  # Шурхіт
    one("mel_grp_7", .4, [(0, marimba(h("G3"), .25), 1), (.14, marimba(h("G3"), .25), .8)], .13, False)          # Тук-тук
    one("mel_grp_8", .4, [(0, chirp(500, 800, .14), 1)], .13, False)                                              # Кулька
    one("mel_grp_9", .9, [(0, bell(h("D4"), .9, .3), 1)], .13)                                                    # Вечір
    one("mel_grp_10", .7, [(0, pluck(h("D4"), .6, .99, 3), 1), (.08, pluck(h("A4"), .6, .99, 3), .8)], .14)     # Дві струни
    one("mel_chn_6", .5, [(0, pad(h("D4"), .5), 1)], .075, False)                                                 # Тінь
    one("mel_chn_7", .4, [(0, drop(600, .15), 1)], .07, False)                                                    # Крапелька
    one("mel_chn_8", .5, [(0, box(h("A5"), .5), 1)], .07, False)                                                  # Пелюстка
    one("mel_chn_9", .9, [(0, bell(h("C5"), .8, .25), 1)], .065)                                                  # Відлуння
    one("mel_chn_10", .4, [(0, chirp(900, 600, .2), 1)], .07, False)                                              # Зітхання


if __name__ == "__main__":
    calls(); short()
    rng = np.random.default_rng(12)  # нові мелодії — зі своїм генератором, старі вже готові
    calls2(); short2()
