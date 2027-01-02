#!/usr/bin/env python3
"""12 (ніч), розділ 21: таблиця емодзі для панелі.
Джерела (ліцензія Unicode V3, див. docs/licenzii.md):
  emoji-test.txt     https://github.com/unicode-org/unicodetools (unicodetools/data/emoji/16.0/emoji-test.txt)
  CLDR annotations   https://github.com/unicode-org/cldr-json (cldr-annotations-full, cldr-annotations-derived-full)
Запуск: python3 tools/make_emoji.py ПАПКА_З_ЗАВАНТАЖЕНИМИ_ФАЙЛАМИ
Результат: android/app/src/main/assets/emoji/emoji.tsv
Рядок: емодзі \t розділ \t чи буває колір шкіри (1/0) \t назва uk \t слова uk \t назва ru \t слова ru \t ... (uk ru en pl de be lt lv et cs sk sl hr mk)
Якщо для мови в CLDR назви немає, береться англійська (з 13 — і для слів пошуку теж додаються англійські).
Колір шкіри не йде окремими рядками: програма дописує його до емодзі сама (лише для простих, з однією людиною).
"""
import json, os, sys

SRC = sys.argv[1]
ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
OUT = os.path.join(ROOT, "android", "app", "src", "main", "assets", "emoji", "emoji.tsv")
LANGS = ["uk", "ru", "en", "pl", "de", "be", "lt", "lv", "et", "cs", "sk", "sl", "hr", "mk"]  # 13: ще дев'ять мов
TONES = ["\U0001F3FB", "\U0001F3FC", "\U0001F3FD", "\U0001F3FE", "\U0001F3FF"]

# Розділи панелі (номер → назва в рядках програми emoji_cat_N). 0 — «Недавні», їх рахує програма.
def category(group, sub):
    if group == "Smileys & Emotion": return 3 if sub == "heart" else 1
    if group == "People & Body": return 2
    if group == "Animals & Nature": return 4
    if group == "Food & Drink": return 5
    if group == "Travel & Places": return 6
    if group == "Activities": return 8 if sub == "event" else 7
    if group in ("Objects", "Symbols"): return 7
    if group == "Flags": return 9
    return None

ann = {}
for l in LANGS:
    a = json.load(open(os.path.join(SRC, "ann_%s.json" % l)))["annotations"]["annotations"]
    d = json.load(open(os.path.join(SRC, "der_%s.json" % l)))["annotationsDerived"]["annotations"]
    m = dict(d); m.update(a); ann[l] = m

def names(e):
    out = []
    for l in LANGS:
        m = ann[l]; x = m.get(e) or m.get(e.replace("\ufe0f", "")) or {}
        tts = (x.get("tts") or [""])[0]
        words = [w for w in x.get("default", []) if w != tts]
        out.append((tts, " ".join(sorted(set(w.replace("\t", " ") for w in words)))))
    return out

rows = []; group = sub = ""
seen = set()
all_fq = set()
lines = open(os.path.join(SRC, "emoji-test.txt"), encoding="utf-8").read().splitlines()
for ln in lines:
    if "; fully-qualified" in ln: all_fq.add("".join(chr(int(c, 16)) for c in ln.split(";")[0].split()))
for ln in lines:
    if ln.startswith("# group:"): group = ln.split(":", 1)[1].strip(); continue
    if ln.startswith("# subgroup:"): sub = ln.split(":", 1)[1].strip(); continue
    if not ln or ln.startswith("#") or "; fully-qualified" not in ln: continue
    e = "".join(chr(int(c, 16)) for c in ln.split(";")[0].split())
    if any(t in e for t in TONES): continue
    c = category(group, sub)
    if c is None or e in seen: continue
    seen.add(e)
    n = names(e)
    if not n[2][0]: continue  # без англійської назви не беремо
    # Колір шкіри: простий емодзі з однією людиною, де варіант = перший символ + тон (+ решта).
    base = e.replace("\ufe0f", "")
    tone = 1 if (base[0] + TONES[2] + base[1:]) in all_fq and "\u200d" not in e else 0
    # Нова мова без назви в CLDR: і назва, і слова пошуку — англійські (старі п'ять мов як були).
    n = [p if p[0] or i < 5 else n[2] for i, p in enumerate(n)]
    rows.append([e, str(c), str(tone)] + [x for pair in n for x in (pair[0] or n[2][0], pair[1])])

os.makedirs(os.path.dirname(OUT), exist_ok=True)
with open(OUT, "w", encoding="utf-8", newline="\n") as f:
    for r in rows: f.write("\t".join(r) + "\n")
print(len(rows), "емодзі", os.path.getsize(OUT), "байт")
