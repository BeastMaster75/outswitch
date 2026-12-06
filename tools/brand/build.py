#!/usr/bin/env python3
"""Generates every outswitch brand asset from the master geometry.

Usage (from the repo root):
    pip install fonttools
    python3 tools/brand/build.py

Needs: Python 3.11+, fonttools, Node with Playwright + Chromium (for PNG
rasterizing) and ImageMagick `convert` (for the Windows .ico).
The wordmark font (Montserrat, SIL OFL) is vendored in tools/brand/fonts/.

Source of truth is tools/brand/geometry.json: the "o/s" mark traced once from
assets/brand/source/original.jpg on a 1024x1024 canvas, plus a geometric
power symbol.
"""
import json
import math
import os
import shutil
import subprocess
import tempfile

from fontTools.pens.svgPathPen import SVGPathPen
from fontTools.pens.transformPen import TransformPen
from fontTools.ttLib import TTFont
from fontTools.varLib.instancer import instantiateVariableFont

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
OUT = os.path.join(ROOT, "assets", "brand")
FONT = os.path.join(HERE, "fonts", "Montserrat[wght].ttf")

# --- Brand tokens (keep in sync with docs/brand.md) -------------------------
INK = "#131416"      # background / dark glyphs
PAPER = "#F2F2F0"    # light glyphs
SIGNAL = "#DE5C0C"   # the slash
MUTED_DARK = "#9A9CA1"   # tagline on dark
MUTED_LIGHT = "#5C5F66"  # tagline on light
LIGHT_BG = "#FFFFFF"
TAGLINE = "Tamper-resistant distraction blocking for Android, controlled from your desktop."

GEO = json.load(open(os.path.join(HERE, "geometry.json")))
GLYPHS, SLASH, PWR = GEO["glyphs"], GEO["slash"], GEO["power"]
MX0, MY0, MX1, MY1 = GEO["bounds"]
MCX, MCY = (MX0 + MX1) / 2, (MY0 + MY1) / 2
MW, MH = MX1 - MX0, MY1 - MY0
LETTER_TOP, LETTER_BOTTOM = 357.0, 668.0   # cap height of the o/s letters

TILE_RADIUS = 0.22   # corner radius as a fraction of tile size
SMALL_PX = 40        # at or below this size the power symbol is dropped


def power_paths():
    """Ring arc + bar as stroke-only path data (round caps)."""
    cx, cy, r, g = PWR["cx"], PWR["cy"], PWR["r"], math.radians(PWR["gap_deg"])
    x1, y = cx + r * math.sin(g), cy - r * math.cos(g)
    x2 = cx - r * math.sin(g)
    ring = f"M{x1:.2f} {y:.2f}A{r} {r} 0 1 1 {x2:.2f} {y:.2f}"
    bar = f"M{cx} {PWR['bar_y0']}L{cx} {PWR['bar_y1']}"
    return ring, bar


RING, BAR = power_paths()


def mark(cx, cy, width, glyph=PAPER, slash=SIGNAL, power=True):
    """SVG group drawing the mark centred at (cx, cy), `width` wide."""
    s = width / MW
    tx, ty = cx - MCX * s, cy - MCY * s
    pw = (f'<path fill="none" stroke="{glyph}" stroke-width="{PWR["stroke"]}" '
          f'stroke-linecap="round" d="{RING}{BAR}"/>') if power else ""
    return (f'<g transform="translate({tx:.3f} {ty:.3f}) scale({s:.5f})">'
            f'<path fill="{glyph}" d="{GLYPHS}"/>{pw}'
            f'<path fill="{slash}" d="{SLASH}"/></g>')


def svg(w, h, body, title="outswitch"):
    return (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {w:g} {h:g}" '
            f'role="img" aria-label="{title}"><title>{title}</title>{body}</svg>\n')


# --- Text as outlines (so SVGs render without the font installed) ----------
_fonts = {}


def font(weight):
    if weight not in _fonts:
        _fonts[weight] = instantiateVariableFont(TTFont(FONT), {"wght": weight})
    return _fonts[weight]


def text_path(text, weight, size, x, y, tracking=0.0, fill=PAPER, anchor="start"):
    """Returns (svg <path>, width, ascender-top offset). y is the baseline."""
    f = font(weight)
    gs, cmap, hmtx = f.getGlyphSet(), f.getBestCmap(), f["hmtx"]
    k = size / f["head"].unitsPerEm
    names = [cmap[ord(c)] for c in text]
    adv = [hmtx[n][0] * k + tracking * size for n in names]
    width = sum(adv) - tracking * size
    if anchor == "middle":
        x -= width / 2
    pen = SVGPathPen(gs)
    cur = x
    for n, a in zip(names, adv):
        gs[n].draw(TransformPen(pen, (k, 0, 0, -k, cur, y)))
        cur += a
    return f'<path fill="{fill}" d="{pen.getCommands()}"/>', width


def ascender(weight):
    """Height of 'h' (ascender) in units of font size."""
    f = font(weight)
    gs = f.getGlyphSet()
    from fontTools.pens.boundsPen import BoundsPen
    bp = BoundsPen(gs)
    gs["h"].draw(bp)
    return bp.bounds[3] / f["head"].unitsPerEm


# --- Compositions ------------------------------------------------------------
def tile(size, radius=TILE_RADIUS, round_=False, mark_frac=0.66, power=True):
    shape = (f'<circle cx="{size/2}" cy="{size/2}" r="{size/2}" fill="{INK}"/>' if round_
             else f'<rect width="{size}" height="{size}" rx="{size*radius:.2f}" fill="{INK}"/>')
    return svg(size, size, shape + mark(size / 2, size / 2, size * mark_frac, power=power))


def lockup_body(x, cy, letter_h, glyph, weight=700):
    """Mark + wordmark; o/s letter height = letter_h, centred on cy.

    Matches the reference: the o/s letters are 1.2x the wordmark's ascender
    height, both are centred on the same line, and the wordmark starts 0.33x
    letter height after the S.
    Returns (svg, total width)."""
    s = letter_h / (LETTER_BOTTOM - LETTER_TOP)
    mw = MW * s
    body = mark(x + mw / 2, cy - (MCY - (LETTER_TOP + LETTER_BOTTOM) / 2) * s, mw, glyph=glyph)
    asc_px = letter_h / 1.2
    size = asc_px / ascender(weight)
    baseline = cy + asc_px / 2
    wx = x + mw + 0.33 * letter_h
    word, ww = text_path("outswitch", weight, size, wx, baseline, tracking=-0.01, fill=glyph)
    return body + word, (wx - x) + ww


def lockup(theme):
    glyph = PAPER if theme == "dark" else INK
    h, pad = 240, 20
    body, w = lockup_body(pad, h / 2, 120, glyph)
    return svg(round(w + 2 * pad), h, body)


def banner(theme, w=1280, h=400, letter_h=110, tagline=True):
    bg = INK if theme == "dark" else LIGHT_BG
    glyph = PAPER if theme == "dark" else INK
    muted = MUTED_DARK if theme == "dark" else MUTED_LIGHT
    body = f'<rect width="{w}" height="{h}" fill="{bg}"/>'
    if theme == "light":
        body += f'<rect x="0.5" y="0.5" width="{w-1}" height="{h-1}" fill="none" stroke="#E4E5E7"/>'
    cy = h / 2 - (30 if tagline else 0)
    _, lw = lockup_body(0, 0, letter_h, glyph)
    lk, _ = lockup_body((w - lw) / 2, cy, letter_h, glyph)
    body += lk
    if tagline:
        t, _ = text_path(TAGLINE, 500, 25, w / 2, cy + letter_h / 2 + 95, fill=muted,
                         anchor="middle")
        body += t
    return svg(w, h, body, "outswitch — tamper-resistant distraction blocking")


# --- Android vector drawables -------------------------------------------------
def vector_drawable(view, width_dp, glyph, slash, comment, power=True):
    s = width_dp / MW
    tx, ty = view / 2 - MCX * s, view / 2 - MCY * s
    pw = f'''
        <path
            android:strokeColor="{glyph}"
            android:strokeWidth="{PWR["stroke"]}"
            android:strokeLineCap="round"
            android:pathData="{RING}{BAR}" />''' if power else ""
    return f'''<?xml version="1.0" encoding="utf-8"?>
<!-- {comment} Generated by tools/brand/build.py; do not edit by hand. -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="{view}dp"
    android:height="{view}dp"
    android:viewportWidth="{view}"
    android:viewportHeight="{view}">
    <group
        android:translateX="{tx:.4f}"
        android:translateY="{ty:.4f}"
        android:scaleX="{s:.6f}"
        android:scaleY="{s:.6f}">
        <path
            android:fillColor="{glyph}"
            android:pathData="{GLYPHS}" />{pw}
        <path
            android:fillColor="{slash}"
            android:pathData="{SLASH}" />
    </group>
</vector>
'''


ADAPTIVE = '''<?xml version="1.0" encoding="utf-8"?>
<!-- Generated by tools/brand/build.py; do not edit by hand. -->
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@color/ic_launcher_background" />
    <foreground android:drawable="@drawable/ic_launcher_foreground" />
    <monochrome android:drawable="@drawable/ic_launcher_monochrome" />
</adaptive-icon>
'''


def argb(hex_):
    return "#FF" + hex_[1:]


def write(rel, text):
    path = os.path.join(OUT, rel)
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w") as f:
        f.write(text)
    return path


def main():
    for d in ("svg", "png", "android", "linux", "windows"):
        shutil.rmtree(os.path.join(OUT, d), ignore_errors=True)

    pad = 30
    mw, mh = MW + 2 * pad, MH + 2 * pad
    S = {}
    S["icon"] = write("svg/icon.svg", tile(1024))
    S["icon-small"] = write("svg/icon-small.svg", tile(1024, mark_frac=0.72, power=False))
    S["icon-square"] = write("svg/icon-square.svg", tile(1024, radius=0))
    S["icon-round"] = write("svg/icon-round.svg", tile(1024, round_=True, mark_frac=0.6))
    S["icon-round-small"] = write("svg/icon-round-small.svg",
                                  tile(1024, round_=True, mark_frac=0.64, power=False))
    write("svg/mark.svg", svg(mw, mh, mark(mw / 2, mh / 2, MW)))
    write("svg/mark-on-light.svg", svg(mw, mh, mark(mw / 2, mh / 2, MW, glyph=INK)))
    write("svg/mark-mono.svg", svg(mw, mh, mark(mw / 2, mh / 2, MW, glyph="currentColor",
                                                 slash="currentColor")))
    write("svg/lockup-on-dark.svg", lockup("dark"))
    write("svg/lockup-on-light.svg", lockup("light"))
    S["banner-dark"] = write("svg/banner-dark.svg", banner("dark"))
    S["banner-light"] = write("svg/banner-light.svg", banner("light"))
    S["social"] = write("svg/social-preview.svg", banner("dark", 1280, 640, letter_h=150))

    jobs = []

    def icon_for(n, round_=False):
        if round_:
            return S["icon-round-small"] if n <= SMALL_PX else S["icon-round"]
        return S["icon-small"] if n <= SMALL_PX else S["icon"]

    def job(src, rel, w, h=None):
        p = os.path.join(OUT, rel)
        os.makedirs(os.path.dirname(p), exist_ok=True)
        jobs.append({"svg": src, "png": p, "w": w, "h": h or w})

    for n in (16, 24, 32, 48, 64, 128, 256, 512, 1024):
        job(icon_for(n), f"png/icon-{n}.png", n)
    job(S["banner-dark"], "png/banner-dark.png", 2560, 800)
    job(S["banner-light"], "png/banner-light.png", 2560, 800)
    job(S["social"], "png/social-preview.png", 1280, 640)

    # Linux (freedesktop hicolor theme)
    for n in (16, 22, 24, 32, 48, 64, 128, 256, 512):
        job(icon_for(n), f"linux/hicolor/{n}x{n}/apps/outswitch.png", n)
    os.makedirs(os.path.join(OUT, "linux/hicolor/scalable/apps"), exist_ok=True)
    shutil.copyfile(S["icon"], os.path.join(OUT, "linux/hicolor/scalable/apps/outswitch.svg"))

    # Windows .ico layers
    tmp = tempfile.mkdtemp()
    ico_layers = []
    for n in (16, 20, 24, 32, 40, 48, 64, 256):
        p = os.path.join(tmp, f"ico-{n}.png")
        jobs.append({"svg": icon_for(n), "png": p, "w": n, "h": n})
        ico_layers.append(p)

    # Android: legacy launcher PNGs + Play Store icon
    for d, n in {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}.items():
        job(icon_for(n), f"android/res/mipmap-{d}/ic_launcher.png", n)
        job(icon_for(n, round_=True), f"android/res/mipmap-{d}/ic_launcher_round.png", n)
    job(S["icon-square"], "android/playstore-icon-512.png", 512)

    jf = os.path.join(tmp, "jobs.json")
    json.dump(jobs, open(jf, "w"))
    subprocess.run(["node", os.path.join(HERE, "render.js"), jf], check=True)
    os.makedirs(os.path.join(OUT, "windows"), exist_ok=True)
    subprocess.run(["convert", *ico_layers, os.path.join(OUT, "windows/outswitch.ico")], check=True)
    shutil.rmtree(tmp)

    # Android: adaptive icon (API 26+) with themed monochrome layer (API 33+).
    write("android/res/mipmap-anydpi-v26/ic_launcher.xml", ADAPTIVE)
    write("android/res/mipmap-anydpi-v26/ic_launcher_round.xml", ADAPTIVE)
    # 108dp canvas; mark 52dp wide keeps it inside the 66dp safe zone.
    write("android/res/drawable/ic_launcher_foreground.xml",
          vector_drawable(108, 52, argb(PAPER), argb(SIGNAL), "Adaptive icon foreground."))
    write("android/res/drawable/ic_launcher_monochrome.xml",
          vector_drawable(108, 52, "#FFFFFFFF", "#FFFFFFFF",
                          "Themed icon layer (Android 13+); the system tints it."))
    # Status-bar icon: flat white, no power symbol (too fine at 24dp).
    write("android/res/drawable/ic_stat_outswitch.xml",
          vector_drawable(24, 22, "#FFFFFFFF", "#FFFFFFFF", "Notification small icon.",
                          power=False))
    write("android/res/values/ic_launcher_background.xml",
          '<?xml version="1.0" encoding="utf-8"?>\n<!-- Generated by tools/brand/build.py -->\n'
          f'<resources>\n    <color name="ic_launcher_background">{INK}</color>\n'
          f'    <color name="brand_ink">{INK}</color>\n'
          f'    <color name="brand_paper">{PAPER}</color>\n'
          f'    <color name="brand_signal">{SIGNAL}</color>\n</resources>\n')
    print("brand assets written to", OUT)


if __name__ == "__main__":
    main()
