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


if __name__ == "__main__":
    write("snd_rec_start.wav", mic_click(), 0.35)
    write("snd_voice_sent.wav", whoosh(), 0.35)
    write("snd_sent.wav", soft_click(), 0.3)
    write("snd_typing.wav", typewriter_key(), 0.3)
    print("готово")
