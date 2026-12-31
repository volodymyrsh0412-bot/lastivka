#!/usr/bin/env python3
"""Перетворює прості SVG (Material Icons, малюнки Ластівки) на VectorDrawable Android.
Підтримує path, circle, rect, ellipse, polygon, g з transform translate/rotate/scale і fill/opacity."""
import re, sys, xml.etree.ElementTree as ET

NS = "{http://www.w3.org/2000/svg}"

def num(v, d=0.0):
    try: return float(re.sub(r"[a-z%]+$", "", v))
    except Exception: return d

def circle_path(cx, cy, r): return f"M{cx-r},{cy}a{r},{r} 0 1,0 {2*r},0a{r},{r} 0 1,0 {-2*r},0z"
def ellipse_path(cx, cy, rx, ry): return f"M{cx-rx},{cy}a{rx},{ry} 0 1,0 {2*rx},0a{rx},{ry} 0 1,0 {-2*rx},0z"

def color(c, default):
    if c is None: return default
    c = c.strip()
    if c in ("none", "transparent"): return None
    if re.match(r"^#[0-9a-fA-F]{3}$", c): c = "#" + "".join(ch*2 for ch in c[1:])
    return c

def transforms(t):
    groups = []
    for kind, args in re.findall(r"(translate|rotate|scale)\(([^)]*)\)", t or ""):
        a = [float(x) for x in re.split(r"[ ,]+", args.strip()) if x]
        if kind == "translate": groups.append(f'android:translateX="{a[0]}" android:translateY="{a[1] if len(a)>1 else 0}"')
        if kind == "rotate":
            g = f'android:rotation="{a[0]}"'
            if len(a) == 3: g += f' android:pivotX="{a[1]}" android:pivotY="{a[2]}"'
            groups.append(g)
        if kind == "scale": groups.append(f'android:scaleX="{a[0]}" android:scaleY="{a[1] if len(a)>1 else a[0]}"')
    return groups

def conv(el, out, ind, fill_default, tint, stroke_default=None, sw_default=None):
    t = el.get("transform")
    if t and el.tag.replace(NS, "") != "g":
        gs = transforms(t)
        for g in gs:
            out.append(f"{ind}<group {g}>"); ind += "  "
        el2 = ET.Element(el.tag, {k: v for k, v in el.attrib.items() if k != "transform"})
        conv(el2, out, ind, fill_default, tint, stroke_default, sw_default)
        for _ in gs:
            ind = ind[:-2]; out.append(f"{ind}</group>")
        return
    tag = el.tag.replace(NS, "")
    fill = color(el.get("fill"), fill_default)
    style = el.get("style", "")
    m = re.search(r"fill:\s*([^;]+)", style)
    if m: fill = color(m.group(1), fill)
    op = el.get("opacity") or el.get("fill-opacity")
    stroke = color(el.get("stroke"), stroke_default) if el.get("stroke") or stroke_default else None
    sw = el.get("stroke-width", sw_default)
    if tag == "g":
        gs = transforms(el.get("transform", "")) or [""]
        for g in gs:
            out.append(f"{ind}<group {g}>"); ind += "  "
        gop = el.get("opacity")
        for ch in el:
            if gop and not ch.get("opacity"): ch.set("opacity", gop)
            conv(ch, out, ind, fill, tint, stroke, sw)
        for _ in gs:
            ind = ind[:-2]; out.append(f"{ind}</group>")
        return
    d = None
    if tag == "path": d = el.get("d")
    elif tag == "circle": d = circle_path(num(el.get("cx")), num(el.get("cy")), num(el.get("r")))
    elif tag == "ellipse": d = ellipse_path(num(el.get("cx")), num(el.get("cy")), num(el.get("rx")), num(el.get("ry")))
    elif tag == "rect":
        x, y, w, h = num(el.get("x")), num(el.get("y")), num(el.get("width")), num(el.get("height"))
        d = f"M{x},{y}h{w}v{h}h{-w}z"
    elif tag == "polygon":
        pts = re.split(r"[ ,]+", el.get("points").strip())
        d = "M" + " L".join(f"{pts[i]},{pts[i+1]}" for i in range(0, len(pts) - 1, 2)) + "z"
    if not d: return
    if el.get("fill") == "none" and not stroke: return
    if d.strip() in ("M0 0h24v24H0z", "M0 0h24v24H0V0z", "M0,0h24v24H0V0z"): return
    a = f'android:pathData="{d}"'
    if fill is not None and el.get("fill") != "none": a += f' android:fillColor="{fill}"'
    if stroke:
        a += f' android:strokeColor="{stroke}" android:strokeWidth="{sw or 1}"'
        if el.get("stroke-linecap"): a += f' android:strokeLineCap="{el.get("stroke-linecap")}"'
    if op: a += f' android:fillAlpha="{op}"' + (f' android:strokeAlpha="{op}"' if stroke else "")
    if fill is None and not stroke: return
    out.append(f"{ind}<path {a}/>")

def main(src, dst, size=None, tint=None):
    root = ET.parse(src).getroot()
    vb = [float(x) for x in re.split(r"[ ,]+", root.get("viewBox", "0 0 24 24").strip())]
    w = size or root.get("width", str(int(vb[2]))).replace("px", "")
    h = size or root.get("height", str(int(vb[3]))).replace("px", "")
    if size and vb[2] != vb[3]:
        h = str(round(float(size) * vb[3] / vb[2]))
    out = ['<?xml version="1.0" encoding="utf-8"?>',
           f'<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="{w}dp" android:height="{h}dp" android:viewportWidth="{vb[2]}" android:viewportHeight="{vb[3]}"' + (f' android:tint="{tint}"' if tint else "") + ">"]
    for el in root: conv(el, out, "  ", "#FF000000", tint)
    out.append("</vector>")
    open(dst, "w").write("\n".join(out) + "\n")

if __name__ == "__main__":
    a = sys.argv
    main(a[1], a[2], a[3] if len(a) > 3 and a[3] != "-" else None, a[4] if len(a) > 4 else None)
