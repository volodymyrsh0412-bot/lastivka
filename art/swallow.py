#!/usr/bin/env python3
"""Малюнки «Ластівки»: ластівка над пшеничним полем. Усе намальовано тут, без чужих картинок."""
NAVY = "#14213D"; RUFOUS = "#B5451B"; CREAM = "#FFF3DC"
SKY = "#BFE3FF"; SKY2 = "#9FD2FF"; FIELD = "#F5C400"; FIELD2 = "#E9B200"; FIELD3 = "#D99E00"

# Ластівка в коробці 100x100, летить угору-праворуч.
WING_FAR = "M60,41 C56,30 48,18 34,6 C44,10 56,20 66,36 Z"
WING_NEAR = "M57,45 C46,40 30,34 6,34 C24,42 40,50 52,54 Z"
BODY = ("M84,27 L77,29.5 C71,29 64,32 59,37 C52,44 46,50 40,56 "
        "L14,74 L36,61 L22,88 L44,62 C52,58 60,53 66,47 C70,43 74,37 76,34 Z")
BELLY = "M76,34 C73,40 68,45 62,49 C56,53 50,57 44,61 C50,55 56,48 62,43 C67,39 71,36 76,34 Z"
HEAD = "M67,32 a7.5,7 0 1,0 15,0 a7.5,7 0 1,0 -15,0 Z"
BEAK = "M80.5,29 L88,28 L81.5,32.5 Z"
FOREHEAD = "M77,28.2 C79,27.4 81,28 81.6,29.6 C80,30.4 78.2,30.2 77,28.2 Z"
THROAT = "M80.8,32.6 C80,35.6 77.6,38.6 73.6,39.2 C72.6,37 74,34.4 76.4,33.4 C78,32.8 79.6,32.8 80.8,32.6 Z"
EYE = "M75.6,30.4 a1.4,1.4 0 1,0 2.8,0 a1.4,1.4 0 1,0 -2.8,0 Z"

def swallow(tx=0, ty=0, s=1.0, rot=0, mono=None):
    if mono:
        parts = [(WING_FAR, mono), (WING_NEAR, mono), (BODY, mono), (HEAD, mono), (BEAK, mono)]
    else:
        parts = [(WING_FAR, "#1d2c4f"), (BODY, NAVY), (BELLY, CREAM), (BEAK, "#2a2a2a"), (HEAD, NAVY), (FOREHEAD, RUFOUS), (THROAT, RUFOUS), (WING_NEAR, NAVY), (EYE, "#ffffff")]
    inner = "".join(f'<path d="{d}" fill="{c}"/>' for d, c in parts)
    return f'<g transform="translate({tx} {ty}) rotate({rot} 50 50) scale({s})">{inner}</g>'

def fields(w, top, h):
    return (f'<rect x="0" y="{top}" width="{w}" height="{h}" fill="{FIELD}"/>'
            f'<path d="M0 {top+h*0.25} Q{w*0.3} {top+h*0.1} {w*0.55} {top+h*0.28} T{w} {top+h*0.22} V{top+h} H0Z" fill="{FIELD2}"/>'
            f'<path d="M0 {top+h*0.6} Q{w*0.35} {top+h*0.45} {w*0.65} {top+h*0.62} T{w} {top+h*0.55} V{top+h} H0Z" fill="{FIELD3}"/>')

def embroidery(y, w, cell=6, color1="#C62828", color2="#14213D"):
    """Смужка вишивки: ромби з хрестиків (свій візерунок)."""
    out = []
    n = int(w // (cell * 6)) + 1
    for i in range(n):
        cx = i * cell * 6 + cell * 3
        for dx, dy, c in [(0, 0, color1), (-1, 1, color1), (1, 1, color1), (0, 2, color1), (-2, 1, color2), (2, 1, color2)]:
            x = cx + dx * cell; yy = y + dy * cell
            out.append(f'<path d="M{x-cell/2+1} {yy+1} L{x+cell/2-1} {yy+cell-1} M{x+cell/2-1} {yy+1} L{x-cell/2+1} {yy+cell-1}" stroke="{c}" stroke-width="1.6" stroke-linecap="round"/>')
    return "".join(out)

def wheat(x, y, rot):
    """Колосок: стебло і зерна-овали по обидва боки."""
    g = [f'<path d="M0 0 Q2 -30 0 -62" stroke="#A97800" stroke-width="2.2" fill="none" stroke-linecap="round"/>']
    for i in range(6):
        yy = -36 - i * 6
        g.append(f'<ellipse cx="-3.4" cy="{yy}" rx="2.6" ry="5" transform="rotate(-28 -3.4 {yy})" fill="#C98F00"/>')
        g.append(f'<ellipse cx="3.4" cy="{yy-3}" rx="2.6" ry="5" transform="rotate(28 3.4 {yy-3})" fill="#D69C00"/>')
    g.append('<ellipse cx="0" cy="-74" rx="2.4" ry="5" fill="#C98F00"/>')
    g.append('<path d="M0 -78 L-1 -96 M-3 -40 L-10 -56 M3 -43 L10 -59" stroke="#B88400" stroke-width="0.8"/>')
    return f'<g transform="translate({x} {y}) rotate({rot})">{"".join(g)}</g>'

def icon_bg(variant):
    if variant == 1:
        return f'<rect width="108" height="60" fill="{SKY}"/>' + fields(108, 60, 48)
    if variant == 2:
        return (f'<rect width="108" height="108" fill="{SKY}"/><circle cx="74" cy="32" r="7" fill="#FFE27A"/>'
                f'<path d="M0 70 Q30 56 60 66 T108 60 V108 H0Z" fill="{FIELD}"/><path d="M0 86 Q40 74 76 86 T108 82 V108 H0Z" fill="{FIELD2}"/>')
    return f'<rect width="108" height="54" fill="{SKY2}"/><rect y="54" width="108" height="54" fill="{FIELD}"/>'

def icon_fg(variant):
    # безпечна зона адаптивного значка: коло радіусом 33 у центрі (54,54)
    # коробка ластівки 100x100 з центром у (47,47); видима частина значка — коло радіусом 36
    if variant == 1: return swallow(23, 19, 0.66, -4)
    if variant == 2: return swallow(23, 20, 0.64, 4)
    return swallow(23, 20, 0.66, -10)

def svg(w, h, body, vb=None):
    vb = vb or f"0 0 {w} {h}"
    return f'<svg xmlns="http://www.w3.org/2000/svg" width="{w}" height="{h}" viewBox="{vb}">{body}</svg>'

if __name__ == "__main__":
    import os
    os.makedirs("out", exist_ok=True)
    for v in (1,):  # обрано варіант 1 (завдання 0.2): небо, рівне поле з м'якими хвилями
        open(f"out/icon{v}_bg.svg", "w").write(svg(108, 108, icon_bg(v)))
        open(f"out/icon{v}_fg.svg", "w").write(svg(108, 108, icon_fg(v)))
        # попередній перегляд: круглий і квадратний обрізи
        full = icon_bg(v) + icon_fg(v)
        open(f"out/icon{v}_square.svg", "w").write(svg(108, 108, f'<clipPath id="c"><rect x="18" y="18" width="72" height="72" rx="14"/></clipPath><g clip-path="url(#c)">{full}</g>'))
        open(f"out/icon{v}_round.svg", "w").write(svg(108, 108, f'<clipPath id="c"><circle cx="54" cy="54" r="36"/></clipPath><g clip-path="url(#c)">{full}</g>'))
    open("out/mono_fg.svg", "w").write(svg(108, 108, swallow(23, 19, 0.66, -4, mono="#000000")))
    open("out/notify.svg", "w").write(svg(24, 24, swallow(-2, -2, 0.28, -4, mono="#FFFFFF").replace("rotate(-4 50 50)", "rotate(-4 50 50)")))
    welcome = (f'<rect width="400" height="300" fill="{SKY}"/>'
               f'<g fill="#ffffff" opacity="0.9"><ellipse cx="80" cy="60" rx="38" ry="12"/><ellipse cx="105" cy="52" rx="24" ry="12"/><ellipse cx="300" cy="40" rx="30" ry="9"/><ellipse cx="320" cy="34" rx="18" ry="9"/></g>'
               + fields(400, 175, 125)
               + "".join(wheat(x, y, r) for x, y, r in [(30, 296, -6), (52, 300, 4), (78, 298, -2), (300, 298, 5), (326, 300, -4), (352, 297, 3), (376, 300, -7), (250, 302, 2), (140, 302, -3)])
               + swallow(120, 40, 1.4, -8))
    open("out/welcome.svg", "w").write(svg(400, 300, welcome))
    open("out/embroidery.svg", "w").write(svg(216, 24, f'<rect width="216" height="24" fill="#FFF8EC"/>' + embroidery(3, 216)))
