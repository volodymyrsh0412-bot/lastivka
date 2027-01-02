#!/usr/bin/env python3
"""12 (ніч), розділ 23: перевірка мелодій числами, бо послухати їх тут не можна.
Найбільша гучність, середня гучність звучання, тиша на початку, тривалість, клацання на стику (для дзвінків, що повторюються),
і чи відрізняються мелодії одного виду в перші дві секунди."""
import glob, os, wave, sys
import numpy as np

RAW = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "android", "app", "src", "main", "res", "raw")


def load(p):
    with wave.open(p) as w:
        r = w.getframerate(); x = np.frombuffer(w.readframes(w.getnframes()), "<i2").astype(float) / 32768
    return x, r


def spec(x, r):
    x = x[: 2 * r]; x = np.pad(x, (0, max(0, 2 * r - len(x))))
    frames = x[: len(x) // 1024 * 1024].reshape(-1, 1024) * np.hanning(1024)
    s = np.log1p(np.abs(np.fft.rfft(frames, axis=1))[:, :200]); return (s - s.mean()) / (s.std() + 1e-9)


bad = 0
rows = []
for kind in ("call", "msg", "grp", "chn"):
    files = sorted(glob.glob(os.path.join(RAW, "mel_%s_*.wav" % kind)), key=lambda p: int(p.rsplit("_", 1)[1][:-4]))
    specs = []
    for p in files:
        x, r = load(p)
        a = np.abs(x); peak = a.max(); loud = np.sqrt((x[a > peak * .03] ** 2).mean())
        lead = np.argmax(a > .01) / r; dur = len(x) / r
        jump = abs(x[0] - x[-1]); clip = (a >= .999).sum()
        rows.append((os.path.basename(p), peak, loud, lead, dur, jump))
        if peak > .95 or clip: print("ПЕРЕВАНТАЖЕННЯ", p); bad += 1
        if lead > .15: print("ДОВГА ТИША НА ПОЧАТКУ", p, lead); bad += 1
        if kind == "call" and jump > .01: print("КЛАЦАННЯ НА СТИКУ", p, jump); bad += 1
        specs.append(spec(x, r))
    for i in range(len(specs)):
        for j in range(i):
            c = float((specs[i] * specs[j]).mean())
            if c > .8: print("СХОЖІ В ПЕРШІ 2 С", os.path.basename(files[i]), os.path.basename(files[j]), round(c, 2)); bad += 1
for n, peak, loud, lead, dur, jump in rows:
    print("%-16s найбільша %.2f  середня %.3f  тиша %.3f с  тривалість %.2f с" % (n, peak, loud, lead, dur))
print("ПЕРЕВІРКА:", "є зауваження" if bad else "усе гаразд", "(%d)" % bad)
sys.exit(1 if bad else 0)
