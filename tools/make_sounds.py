#!/usr/bin/env python3
"""Зб. 10, пункт 13Б: власні короткі й тихі звуки Ластівки, синтезовані цим скриптом (чужих записів немає).
Запуск: python3 tools/make_sounds.py → android/app/src/main/res/raw/snd_*.wav"""
import math, os, random, struct, wave

RATE = 22050
OUT = os.path.join(os.path.dirname(__file__), "..", "android", "app", "src", "main", "res", "raw")
random.seed(1)


def write(name, samples, vol=0.5):
    peak = max(1e-9, max(abs(s) for s in samples))
    data = b"".join(struct.pack("<h", int(max(-1, min(1, s / peak * vol)) * 32767)) for s in samples)
    with wave.open(os.path.join(OUT, name), "wb") as w:
        w.setnchannels(1); w.setsampwidth(2); w.setframerate(RATE); w.writeframes(data)


def env(i, n, attack=0.004, release=None):
    t = i / RATE; a = min(1.0, t / attack) if attack > 0 else 1.0
    r = (n - i) / n if release is None else min(1.0, (n - i) / (release * RATE))
    return a * r


def mic_click():
    # Щиглик мікрофона: дуже короткий шумовий клац і тихий вищий «тік», 60 мс.
    n = int(0.06 * RATE); out = []
    for i in range(n):
        t = i / RATE
        click = (random.uniform(-1, 1) * math.exp(-t * 900)) * 0.7
        tick = math.sin(2 * math.pi * 1500 * t) * math.exp(-t * 70) * 0.5
        out.append((click + tick) * env(i, n, 0.0005))
    return out


def whoosh():
    # «Полетіло»: шум, що швидко піднімається вгору і стихає, 280 мс.
    n = int(0.28 * RATE); out = []; lp = 0.0
    for i in range(n):
        t = i / RATE; p = i / n
        alpha = 0.05 + 0.6 * p                      # фільтр відкривається — звук «вгору»
        lp += alpha * (random.uniform(-1, 1) - lp)
        tone = math.sin(2 * math.pi * (300 + 900 * p * p) * t) * 0.25
        shape = math.sin(math.pi * p) ** 1.5
        out.append((lp + tone) * shape)
    return out


def pop():
    """Текст надіслано: м'який щиглик і короткий висхідний тон, 0,13 с — чути і в навушниках Bluetooth."""
    import math as _m
    n = int(RATE * 0.13); out = []; ph = 0.0
    for i in range(n):
        t = i / n
        ph += 2 * _m.pi * (620 + 520 * t) / RATE
        out.append(_m.sin(ph) * (1 - t) ** 2 * min(1.0, i / (RATE * 0.004)))
    c = soft_click()
    for i in range(min(len(c), n)):
        out[i] = 0.6 * out[i] + 0.6 * c[i]
    return out


def soft_click():
    # Текст надіслано: м'який низький щиглик, 45 мс.
    n = int(0.045 * RATE); out = []
    for i in range(n):
        t = i / RATE
        out.append((math.sin(2 * math.pi * 620 * t) * 0.8 + math.sin(2 * math.pi * 930 * t) * 0.2) * math.exp(-t * 95) * env(i, n, 0.002))
    return out


def typewriter_key():
    # Удар клавіші друкарської машинки: клац і глухий стук, 70 мс.
    n = int(0.07 * RATE); out = []; lp = 0.0
    for i in range(n):
        t = i / RATE
        lp += 0.35 * (random.uniform(-1, 1) - lp)
        clack = lp * math.exp(-t * 160)
        thump = math.sin(2 * math.pi * 180 * t) * math.exp(-t * 60) * 0.6
        out.append((clack + thump) * env(i, n, 0.0008))
    return out


def mic_double():
    """Початок запису: подвійний щиглик «тік-так», 0,13 с. Один клац на 60 мс губився в навушниках Bluetooth."""
    a = mic_click(); b = mic_click(); gap = int(RATE * 0.07)
    out = [0.0] * (gap + len(b))
    for i, x in enumerate(a): out[i] += 0.8 * x
    for i, x in enumerate(b): out[gap + i] += x
    return out


def louder(name, vol):
    """Готовий звук — гучніше, без зміни самого звуку."""
    with wave.open(os.path.join(OUT, name), "rb") as w:
        d = struct.unpack("<%dh" % w.getnframes(), w.readframes(w.getnframes()))
    write(name, [x / 32768 for x in d], vol)


# ---------------------------------------------------------------- 11.6: по п'ять звуків на кожну дію
# Теперішні звуки (snd_sent.wav тощо) не переробляються: вони лишаються першими в кожному наборі.
# Нові — snd_<дія>_2.wav … snd_<дія>_5.wav. Запуск лише нових: python3 tools/make_sounds.py nabir
# Кожен звук має власний характер (дзвін, стук, свист, акорд…), а не той самий тон вище.
# Частоти 400–3000 Гц, щоб було чути в динаміку телефона; краї згладжені, без тріску; гучність вирівняна.

def tone(freq, dur, decay=8.0, shape="sine", attack=0.004, vib=0.0, vib_rate=6.0, f_end=None):
    n = int(dur * RATE); out = []; ph = 0.0
    for i in range(n):
        t = i / RATE; p = i / n
        f = freq if f_end is None else freq * (f_end / freq) ** p
        f *= 1 + vib * math.sin(2 * math.pi * vib_rate * t)
        ph += 2 * math.pi * f / RATE
        if shape == "sine": x = math.sin(ph)
        elif shape == "tri": x = 2 / math.pi * math.asin(math.sin(ph))
        else:  # м'який «квадрат»: кілька непарних гармонік, без різкості
            x = math.sin(ph) + math.sin(3 * ph) / 3 + math.sin(5 * ph) / 6
        out.append(x * math.exp(-t * decay) * min(1.0, t / attack if attack else 1.0))
    return out


def bell(freq, dur, decay=7.0):
    # Дзвін: негармонічні обертони, що згасають з різною швидкістю.
    n = int(dur * RATE); out = []
    parts = [(1.0, 1.0, 1.0), (2.76, 0.45, 1.7), (5.40, 0.25, 2.6), (8.93, 0.12, 3.5)]
    for i in range(n):
        t = i / RATE
        out.append(sum(a * math.sin(2 * math.pi * freq * m * t) * math.exp(-t * decay * d) for m, a, d in parts) * min(1.0, t / 0.002))
    return out


def pluck(freq, dur):
    # Щипок струни (Карплус — Стронг): «арфа».
    n = int(dur * RATE); period = max(2, int(RATE / freq))
    buf = [random.uniform(-1, 1) for _ in range(period)]; out = []
    for i in range(n):
        x = buf[i % period]; nxt = buf[(i + 1) % period]
        buf[i % period] = 0.996 * 0.5 * (x + nxt)
        out.append(x)
    return out


def noise_burst(dur, bright=0.5, decay=120.0):
    n = int(dur * RATE); out = []; lp = 0.0; prev = 0.0
    for i in range(n):
        t = i / RATE
        lp += bright * (random.uniform(-1, 1) - lp)
        hp = lp - prev; prev = lp
        out.append(hp * math.exp(-t * decay))
    return out


def mix(*parts):
    """parts: (початок у секундах, звук, гучність)."""
    total = max(int(st * RATE) + len(x) for st, x, _ in parts)
    out = [0.0] * total
    for st, x, g in parts:
        o = int(st * RATE)
        for i, v in enumerate(x): out[o + i] += g * v
    return out


def fade(x, ms=4):
    n = len(x); k = max(1, int(ms / 1000 * RATE))
    return [v * min(1.0, i / k, (n - 1 - i) / k) for i, v in enumerate(x)]


def write_rms(name, samples, rms_target, peak=0.95):
    """Однакова гучність у наборі: вирівнювання за середньою гучністю (RMS), без перевищення піку."""
    x = fade(samples)
    g = rms_target / (loudness(x) or 1e-9)
    pk = max(abs(v) for v in x) * g
    if pk > peak: g *= peak / pk
    data = b"".join(struct.pack("<h", int(max(-1, min(1, v * g)) * 32767)) for v in x)
    with wave.open(os.path.join(OUT, name), "wb") as w:
        w.setnchannels(1); w.setsampwidth(2); w.setframerate(RATE); w.writeframes(data)


def loudness(x, win=0.03):
    """Гучність на слух для коротких звуків: найгучніше місце (середня гучність у вікні 30 мс)."""
    k = max(1, min(len(x), int(win * RATE)))
    sq = [v * v for v in x]; cur = sum(sq[:k]); best = cur
    for i in range(k, len(sq)):
        cur += sq[i] - sq[i - k]; best = max(best, cur)
    return math.sqrt(best / k)


def file_rms(name):
    with wave.open(os.path.join(OUT, name), "rb") as w:
        d = struct.unpack("<%dh" % w.getnframes(), w.readframes(w.getnframes()))
    return loudness([v / 32768 for v in d])


def set_sent():
    return {
        2: mix((0, tone(900, 0.16, 18, f_end=1900), 1.0)),                                   # Краплина
        3: bell(1760, 0.5, 6.5),                                                             # Дзвіночок
        4: mix((0, tone(784, 0.09, 20, "tri"), 1.0), (0.09, tone(1175, 0.14, 16, "tri"), 1.0)),  # Два тони
        5: mix((0, noise_burst(0.06, 0.7, 140), 0.4), (0, tone(1100, 0.09, 35, "tri"), 1.0)),  # Стук
    }


def set_received():
    return {
        2: mix((0, pluck(1047, 0.35), 1.0), (0.09, pluck(880, 0.35), 0.9), (0.18, pluck(698, 0.4), 0.9)),  # Арфа
        3: tone(2637, 0.5, 7, vib=0.004, vib_rate=7),                                         # Дзінь
        4: mix((0, tone(1320, 0.06, 5, "sq"), 1.0), (0.11, tone(1320, 0.06, 5, "sq"), 1.0)),  # Два сигнали
        5: mix((0, tone(523, 0.5, 5, attack=0.03), 0.8), (0, tone(659, 0.5, 5, attack=0.03), 0.7), (0, tone(784, 0.5, 5, attack=0.03), 0.6)),  # Акорд
    }


def set_rec_start():
    # Не довше 0,18 с: запис починається через 0,26 с після звуку, тож звук у голосове не потрапляє.
    return {
        2: tone(1000, 0.12, 6),                                                              # Біп
        3: mix((0, tone(700, 0.065, 10, "tri"), 1.0), (0.075, tone(1050, 0.08, 10, "tri"), 1.0)),  # Два тони вгору
        4: mix((0, noise_burst(0.03, 0.9, 250), 0.5), (0, tone(2200, 0.06, 45, "tri"), 1.0)),  # Клац
        5: mix(*[(k * 0.027, tone(1200 if k % 2 == 0 else 1500, 0.027, 0, attack=0.002), 1.0) for k in range(6)]),  # Трель
    }


def set_rec_end():
    return {
        2: mix((0, tone(1050, 0.065, 10, "tri"), 1.0), (0.075, tone(700, 0.09, 10, "tri"), 1.0)),  # Два тони вниз
        3: mix((0, noise_burst(0.035, 0.6, 200), 0.5), (0, tone(900, 0.1, 30, "tri"), 1.0)),   # Глухий клац
        4: mix((0, noise_burst(0.03, 0.8, 250), 0.5), (0, tone(1600, 0.06, 50, "tri"), 1.0),
               (0.1, noise_burst(0.03, 0.8, 250), 0.5), (0.1, tone(1600, 0.06, 50, "tri"), 1.0)),  # Подвійний клац
        5: bell(440, 0.55, 5),                                                               # Гонг
    }


def set_voice_sent():
    flutter = [v * (0.5 + 0.5 * math.sin(2 * math.pi * 26 * i / RATE)) * math.sin(math.pi * i / len(nb)) for nb in [noise_burst(0.32, 0.5, 0)] for i, v in enumerate(nb)]
    return {
        2: flutter,                                                                          # Крила
        3: [v * math.sin(math.pi * i / int(0.35 * RATE)) for i, v in enumerate(tone(400, 0.35, 0, f_end=2400, attack=0.01))],  # Ракета
        4: tone(1500, 0.3, 4, vib=0.03, vib_rate=9, f_end=2200, attack=0.02),                 # Свист
        5: mix((0, tone(660, 0.12, 12, "tri"), 1.0), (0.11, tone(880, 0.12, 12, "tri"), 1.0), (0.22, tone(1100, 0.16, 10, "tri"), 1.0)),  # Три ноти
    }


def set_typing():
    # Не довше 0,1 с: звук повторюється, поки людина друкує.
    return {
        2: mix((0, noise_burst(0.025, 0.95, 300), 1.0), (0, tone(3000, 0.02, 200), 0.4)),     # Клавіатура
        3: tone(1400, 0.045, 60, f_end=2400),                                                # Крапелька
        4: mix((0, tone(1800, 0.03, 140), 1.0), (0, noise_burst(0.02, 0.8, 300), 0.5)),       # Тік
        5: [v * math.sin(math.pi * i / int(0.06 * RATE)) for i, v in enumerate(noise_burst(0.06, 0.35, 0))],  # Олівець
    }


def set_error():
    return {
        2: mix((0, tone(440, 0.12, 6, "sq"), 1.0), (0.15, tone(330, 0.16, 6, "sq"), 1.0)),   # Два низькі
        3: tone(392, 0.35, 3, "sq", attack=0.01),                                            # Гудок
        4: mix((0, tone(880, 0.11, 12), 1.0), (0.11, tone(660, 0.11, 12), 1.0), (0.22, tone(440, 0.16, 10), 1.0)),  # Три ноти вниз
        5: mix(*[(k * 0.09, tone(520 if k % 2 == 0 else 370, 0.085, 8, "sq"), 1.0) for k in range(4)]),  # Відмова
    }


SETS = {"sent": set_sent, "received": set_received, "rec_start": set_rec_start, "rec_end": set_rec_end,
        "voice_sent": set_voice_sent, "typing": set_typing, "error": set_error}


def make_sets():
    for kind, fn in SETS.items():
        target = file_rms("snd_%s.wav" % kind)   # як теперішній звук цієї дії
        for k, x in fn().items():
            write_rms("snd_%s_%d.wav" % (kind, k), x, target)


if __name__ == "__main__" and len(__import__("sys").argv) > 1 and __import__("sys").argv[1] == "nabir":
    make_sets()
    print("готово: нові звуки")
    raise SystemExit(0)

if __name__ == "__main__":
    write("snd_rec_start.wav", mic_double(), 0.9)
    write("snd_voice_sent.wav", whoosh(), 0.9)
    write("snd_sent.wav", pop(), 0.8)
    write("snd_typing.wav", typewriter_key(), 0.6)
    for f in ("snd_received.wav", "snd_rec_end.wav", "snd_error.wav"): louder(f, 0.8)
    print("готово")
