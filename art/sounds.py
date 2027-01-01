# Власні звуки Ластівки для чату (частина А5). Згенеровано цим скриптом, тож ліцензія та сама, що в коду.
# Запуск: python3 art/sounds.py → android/app/src/main/res/raw/snd_*.wav
import math, struct, wave

RATE = 22050

def tone(parts, name):
    """parts: список (частота початку, частота кінця, тривалість с, гучність)."""
    frames = []
    for f0, f1, dur, vol in parts:
        n = int(RATE * dur)
        phase = 0.0
        for i in range(n):
            t = i / n
            f = f0 + (f1 - f0) * t
            phase += 2 * math.pi * f / RATE
            env = min(1.0, i / (RATE * 0.005)) * (1 - t) ** 1.5  # м'який початок і згасання
            frames.append(int(32767 * vol * env * (math.sin(phase) + 0.25 * math.sin(2 * phase)) / 1.25))
    with wave.open(f"android/app/src/main/res/raw/{name}.wav", "wb") as w:
        w.setnchannels(1); w.setsampwidth(2); w.setframerate(RATE)
        w.writeframes(b"".join(struct.pack("<h", v) for v in frames))

tone([(880, 1320, 0.09, 0.5)], "snd_sent")                       # надіслано: короткий «фюіть» угору
tone([(1320, 990, 0.08, 0.45), (990, 990, 0.1, 0.4)], "snd_received")  # отримано: дві ноти вниз
tone([(660, 660, 0.06, 0.5), (990, 990, 0.08, 0.5)], "snd_rec_start")  # початок запису
tone([(990, 990, 0.06, 0.5), (660, 660, 0.08, 0.5)], "snd_rec_end")    # кінець запису
tone([(330, 220, 0.25, 0.55)], "snd_error")                      # помилка: низький спад
