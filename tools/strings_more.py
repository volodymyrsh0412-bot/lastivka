# 13: спільний запис написів для нових мов (be, lt, lv, et, cs, sk, sl, hr, mk).
# Кожна мова — свій файл tools/strings_КОД.py зі словниками P (написи), PL (множина) і FORMS (назви форм чисел цієї мови).
# Запуск: python3 tools/strings_КОД.py → android/app/src/main/res/values-КОД/strings.xml. XML руками не правити.
import os, sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from strings_uk import esc, S, PL as S_PL  # noqa: E402

def write(code, P, PL, FORMS):
    root = os.path.dirname(HERE)
    out = ['<?xml version="1.0" encoding="utf-8"?>', "<resources>"]
    for k in S:  # порядок як в українському файлі
        if k not in P: continue
        v = P[k]
        fmt = "%" in v and "$" in v
        out.append(f'    <string name="{k}"{"" if fmt or "%" not in v else " formatted=\"false\""}>{esc(v)}</string>')
    for k in S_PL:
        if k not in PL: continue
        forms = PL[k]
        assert len(forms) == len(FORMS), (code, k)
        out.append(f'    <plurals name="{k}">')
        for q, v in zip(FORMS, forms):
            out.append(f'        <item quantity="{q}">{esc(v)}</item>')
        out.append("    </plurals>")
    out.append("</resources>")
    d = os.path.join(root, "android/app/src/main/res/values-" + code)
    os.makedirs(d, exist_ok=True)
    open(os.path.join(d, "strings.xml"), "w").write("\n".join(out) + "\n")
    print(f"{code}: {len(P)} написів, {len(PL)} множин; немає: {sorted(set(S) - set(P))[:20]}")
