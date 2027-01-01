#!/usr/bin/env python3
# Перевірка перекладів (11.6). Запуск: python3 tools/check_strings.py
# Порівнює ru, en, pl, de з українськими написами (tools/strings_uk.py):
# ті самі ключі; ті самі %1$s, %d, %%; стільки ж «|» і переносів рядка;
# немає порожніх написів; немає чужих літер і забутих українських слів.
# Кирилиця в pl, de, en дозволена лише в словах Ластівка, Ніка і назвах мов.
import os, re, sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from strings_uk import S, PL as S_PL  # noqa: E402
import strings_ru, strings_en, strings_pl, strings_de  # noqa: E402

LANGS = [("ru", strings_ru.R, strings_ru.PL), ("en", strings_en.E, strings_en.PL),
         ("pl", strings_pl.P, strings_pl.PL), ("de", strings_de.D, strings_de.PL)]
PH = re.compile(r"%(?:\d+\$)?0?\d*[sdf]|%%")
CYR = re.compile(r"[\u0400-\u04FF\u0500-\u052F]+")
# Дозволені кириличні слова в латинських мовах.
ALLOWED_CYR = {"Ластівка", "Ніка", "Українська", "Русский"}
# Українські літери, яких немає в російській; у російській дозволені лише в назвах.
UK_ONLY = re.compile(r"[іїєґІЇЄҐ’]")
RU_ALLOWED = ("Ластів", "Ніка", "Ніки", "Ніке", "Ніку", "Нікой", "Українськ")
LATIN_EXTRA = {"pl": "ąćęłńóśźżĄĆĘŁŃÓŚŹŻ", "de": "äöüßÄÖÜ", "en": ""}

def placeholders(v):
    return sorted(PH.findall(v))

def check(code, D, P):
    err = []
    miss = sorted(set(S) - set(D)); extra = sorted(set(D) - set(S))
    if miss: err.append(f"немає ключів: {miss}")
    if extra: err.append(f"зайві ключі: {extra}")
    if sorted(P) != sorted(S_PL): err.append(f"множина (plurals) інша: {sorted(P)}")
    for k, u in S.items():
        v = D.get(k)
        if v is None: continue
        if not v.strip(): err.append(f"{k}: порожній напис")
        if placeholders(v) != placeholders(u): err.append(f"{k}: заповнювачі {placeholders(v)} замість {placeholders(u)}")
        if v.count("|") != u.count("|"): err.append(f"{k}: «|» {v.count('|')} замість {u.count('|')}")
        if v.count("\n") != u.count("\n"): err.append(f"{k}: переносів {v.count(chr(10))} замість {u.count(chr(10))}")
        if code == "ru":
            for w in re.findall(r"[\w’']+", v):
                if UK_ONLY.search(w) and not w.startswith(RU_ALLOWED):
                    err.append(f"{k}: українське слово «{w}»"); break
        else:
            for w in CYR.findall(v):
                if w not in ALLOWED_CYR:
                    err.append(f"{k}: кирилиця «{w}»"); break
            bad = set(re.findall(r"[^\x00-\x7F]", v)) - set(LATIN_EXTRA[code]) - set("«»„“”‘’–—…•·×→←↑↓ ") - set("".join(ALLOWED_CYR))
            bad = {c for c in bad if c.isalpha()}
            if bad: err.append(f"{k}: чужі літери {sorted(bad)}")
    for k, forms in P.items():
        for f in forms:
            if not f.strip(): err.append(f"{k}: порожня форма множини")
            if placeholders(f) != ["%d"]: err.append(f"{k}: форма «{f}» без %d")
    return err

def main():
    total = 0
    for code, D, P in LANGS:
        e = check(code, D, P)
        total += len(e)
        print(f"{code}: {len(D)} написів, {len(P)} множин, помилок: {len(e)}")
        for x in e: print("   ", x)
    if total:
        print("Перевірку перекладів НЕ пройдено."); sys.exit(1)
    print("Перевірку перекладів пройдено.")

if __name__ == "__main__":
    main()
