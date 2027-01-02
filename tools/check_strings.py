#!/usr/bin/env python3
# Перевірка перекладів (11.6, 13). Запуск: python3 tools/check_strings.py
# Порівнює всі мови з українськими написами (tools/strings_uk.py):
# ті самі ключі; ті самі %1$s, %d, %%; стільки ж «|» і переносів рядка;
# немає порожніх написів; немає чужих літер і забутих українських слів.
# Латинські мови: дозволені лише літери цієї мови; кирилиця — лише в словах Ластівка, Ніка і назвах мов.
# Білоруська й македонська (кирилиця): окреме правило — літер, яких у мові немає, бути не може (крім назв).
# Нова мова (13) береться, лише якщо є її файл tools/strings_КОД.py.
import importlib, os, re, sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from strings_uk import S, PL as S_PL  # noqa: E402

PH = re.compile(r"%(?:\d+\$)?0?\d*[sdf]|%%")
CYR = re.compile(r"[\u0400-\u04FF\u0500-\u052F]+")
# Назви мов у списку мов: кожна пишеться своєю мовою, тож у будь-якому перекладі вони дозволені.
LANG_NAMES = {"Українська", "Русский", "English", "Polski", "Deutsch", "Беларуская", "Lietuvių", "Latviešu", "Eesti",
              "Čeština", "Slovenčina", "Slovenščina", "Hrvatski", "Македонски"}
# Слова, які не перекладаються (розділ 5, пункт 8) і можуть стояти в будь-якій мові.
KEEP = {"Ластівка", "Ластівку", "Ластівки", "Ластівці", "Ластівкою", "Ніка", "Ніку", "Ніки", "Ніці", "Нікою"}
ALLOWED_CYR = KEEP | {n for n in LANG_NAMES if CYR.fullmatch(n)}
# Українські літери, яких немає в російській; у російській дозволені лише в назвах.
UK_ONLY = re.compile(r"[іїєґІЇЄҐ’]")
RU_ALLOWED = ("Ластів", "Ніка", "Ніки", "Ніке", "Ніку", "Нікой", "Українськ")
LATIN_EXTRA = {
    "pl": "ąćęłńóśźżĄĆĘŁŃÓŚŹŻ", "de": "äöüßÄÖÜ", "en": "",
    "lt": "ąčęėįšųūžĄČĘĖĮŠŲŪŽ", "lv": "āčēģīķļņšūžĀČĒĢĪĶĻŅŠŪŽ", "et": "äöõüšžÄÖÕÜŠŽ",
    "cs": "áčďéěíňóřšťúůýžÁČĎÉĚÍŇÓŘŠŤÚŮÝŽ", "sk": "áäčďéíĺľňóôŕšťúýžÁÄČĎÉÍĹĽŇÓÔŔŠŤÚÝŽ",
    "sl": "čšžČŠŽ", "hr": "čćđšžČĆĐŠŽ",
}
# Кириличні мови: літери, яких у мові немає (крім назв і слів, що не перекладаються).
CYR_FORBIDDEN = {
    "be": "ищїєґИЩЇЄҐ",   # у білоруській немає и, щ, ї, є, ґ (і є)
    "mk": "іїєґыэъьщюяІЇЄҐЫЭЪЬЩЮЯ",
}
CYR_LANGS = set(CYR_FORBIDDEN)
PUNCT = set("«»„“”‘’‚–—…•·×→←↑↓ ")

LANGS = [("ru", "R"), ("en", "E"), ("pl", "P"), ("de", "D"),
         ("be", "P"), ("lt", "P"), ("lv", "P"), ("et", "P"), ("cs", "P"), ("sk", "P"), ("sl", "P"), ("hr", "P"), ("mk", "P")]
# Скільки форм множини в кожній мові: старі мови — 4 (як в українському файлі), нові — за FORMS у своєму файлі.
OLD = {"ru", "en", "pl", "de"}

def placeholders(v):
    return sorted(PH.findall(v))

def strip_names(v):
    for n in sorted(LANG_NAMES | KEEP, key=len, reverse=True): v = v.replace(n, " ")
    return v

def check(code, D, P, forms_n):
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
        if code in ("ru",):
            for w in re.findall(r"[\w’']+", v):
                if UK_ONLY.search(w) and not w.startswith(RU_ALLOWED) and w not in LANG_NAMES:
                    err.append(f"{k}: українське слово «{w}»"); break
        elif code in CYR_LANGS:
            t = strip_names(v)
            bad = sorted(set(t) & set(CYR_FORBIDDEN[code]))
            if bad: err.append(f"{k}: літери, яких немає в мові: {bad} у «{v[:60]}»")
            lat = [w for w in re.findall(r"[A-Za-zÀ-žА-я]+", t) if re.search(r"[A-Za-zÀ-ž]", w) and CYR.search(w)]
            if lat: err.append(f"{k}: змішані літери «{lat[0]}»")

        else:
            for w in CYR.findall(v):
                if w not in ALLOWED_CYR:
                    err.append(f"{k}: кирилиця «{w}»"); break
            t = strip_names(v)
            bad = set(re.findall(r"[^\x00-\x7F]", t)) - set(LATIN_EXTRA[code]) - PUNCT
            bad = {c for c in bad if c.isalpha()}
            if bad: err.append(f"{k}: чужі літери {sorted(bad)}")
        # Забутий український напис: довгий текст, що збігся з українським слово в слово.
        if code != "ru" and len(u) > 12 and v == u and CYR.search(u): err.append(f"{k}: лишився український текст")
    for k, forms in P.items():
        if len(forms) != forms_n: err.append(f"{k}: форм {len(forms)} замість {forms_n}")
        for f in forms:
            if not f.strip(): err.append(f"{k}: порожня форма множини")
            if placeholders(f) != ["%d"]: err.append(f"{k}: форма «{f}» без %d")
    return err

def main():
    total = 0
    for code, var in LANGS:
        try: mod = importlib.import_module("strings_" + code)
        except ModuleNotFoundError:
            if code in OLD: raise
            continue
        D, P = getattr(mod, var), mod.PL
        forms_n = 4 if code in OLD else len(mod.FORMS)
        e = check(code, D, P, forms_n)
        total += len(e)
        print(f"{code}: {len(D)} написів, {len(P)} множин, помилок: {len(e)}")
        for x in e: print("   ", x)
    if total:
        print("Перевірку перекладів НЕ пройдено."); sys.exit(1)
    print("Перевірку перекладів пройдено.")

if __name__ == "__main__":
    main()
