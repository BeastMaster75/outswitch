#!/usr/bin/env python3
"""Generates every outswitch brand asset from the master geometry.

Usage (from the repo root):
    pip install fonttools
    python3 tools/brand/build.py

Needs: Python 3.11+, fonttools, Node with Playwright + Chromium (for PNG
rasterizing), ImageMagick `convert` (for the Windows .ico), and the Inter
font family (OFL) installed at INTER_DIR.

Source of truth is tools/brand/geometry.json: the "o/s" mark traced once from
assets/brand/source/original.jpg, on a 1024x1024 canvas.
"""
import json
import os
import shutil
import subprocess
import tempfile

from fontTools.pens.svgPathPen import SVGPathPen
from fontTools.pens.transformPen import TransformPen
from fontTools.ttLib import TTFont

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
OUT = os.path.join(ROOT, "assets", "brand")
INTER_DIR = os.environ.get("INTER_DIR", "/usr/share/fonts/opentype/inter")

# --- Brand tokens (keep in sync with docs/brand.md) -------------------------
INK = "#141517"      # background / dark glyphs
PAPER = "#F1F1F1"    # light glyphs
SIGNAL = "#E96513"   # the slash
MUTED_DARK = "#9A9CA1"   # tagline on dark
MUTED_LIGHT = "#5C5F66"  # tagline on light
LIGHT_BG = "#FFFFFF"

GEO = json.load(open(os.path.join(HERE, "geometry.json")))
GLYPHS, SLASH = GEO["glyphs"], GEO["slash"]
# Visual bounds of the mark inside the 1024 canvas.
MX0, MX1, MY0, MY1 = 169.0, 849.5, 203.8, 819.5
MCX, MCY = (MX0 + MX1) / 2, (MY0 + MY1) / 2
MW, MH = MX1 - MX0, MY1 - MY0

TILE_RADIUS = 0.22  # corner radius as a fraction of tile size (matches source)


def mark(cx, cy, width, glyph=PAPER, slash=SIGNAL):
    """SVG group drawing the mark centred at (cx, cy), `width` wide."""
    s = width / MW
    tx, ty = cx - MCX * s, cy - MCY * s
    return (f'<g transform="translate({tx:.3f} {ty:.3f}) scale({s:.5f})">'
            f'<path fill="{glyph}" d="{GLYPHS}"/>'
            f'<path fill="{slash}" d="{SLASH}"/></g>')


def svg(w, h, body, title="outswitch"):
    return (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {w} {h}" '
            f'role="img" aria-label="{title}"><title>{title}</title>{body}</svg>\n')


# --- Text as outlines (so SVGs render without the font installed) ----------
_fonts = {}


def text_path(text, weight, size, x, y, tracking=0.0, fill=PAPER, anchor="start"):
    """Returns (svg <path>, width). y is the baseline. tracking in em."""
    name = {"semibold": "InterDisplay-SemiBold.otf",
            "regular": "Inter-Regular.otf",
            "medium": "Inter-Medium.otf"}[weight]
    font = _fonts.setdefault(name, TTFont(os.path.join(INTER_DIR, name)))
    gs, cmap, hmtx = font.getGlyphSet(), font.getBestCmap(), font["hmtx"]
    upm = font["head"].unitsPerEm
    k = size / upm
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


def x_height(weight, size):
    name = {"semibold": "InterDisplay-SemiBold.otf", "regular": "Inter-Regular.otf",
            "medium": "Inter-Medium.otf"}[weight]
    font = _fonts.setdefault(name, TTFont(os.path.join(INTER_DIR, name)))
    return font["OS/2"].sxHeight * size / font["head"].unitsPerEm


# --- Compositions ------------------------------------------------------------
def tile(size, inset=0.0, radius=TILE_RADIUS, round_=False, mark_frac=0.62):
    a = size * inset
    side = size - 2 * a
    shape = (f'<circle cx="{size/2}" cy="{size/2}" r="{side/2}" fill="{INK}"/>' if round_
             else f'<rect x="{a}" y="{a}" width="{side}" height="{side}" '
                  f'rx="{side*radius:.2f}" fill="{INK}"/>')
    return svg(size, size, shape + mark(size / 2, size / 2, side * mark_frac))


def lockup(theme):
    """Horizontal mark + wordmark. Height 200."""
    glyph = PAPER if theme == "dark" else INK
    h = 200
    m = mark(100, h / 2, 170, glyph=glyph)
    size = 72 / x_height("semibold", 1)  # wordmark x-height = 72px
    word, ww = text_path("outswitch", "semibold", size, 210, h / 2 + 72 / 2,
                         tracking=-0.02, fill=glyph)
    w = 210 + ww + 10
    return svg(round(w), h, m + word)


def banner(theme, w=1280, h=400, tagline=True):
    bg = INK if theme == "dark" else LIGHT_BG
    glyph = PAPER if theme == "dark" else INK
    muted = MUTED_DARK if theme == "dark" else MUTED_LIGHT
    body = f'<rect width="{w}" height="{h}" fill="{bg}"/>'
    if theme == "light":
        body += (f'<rect x="0.5" y="0.5" width="{w-1}" height="{h-1}" fill="none" '
                 f'stroke="#E4E5E7"/>')
    xh = 64
    size = xh / x_height("semibold", 1)
    word, ww = text_path("outswitch", "semibold", size, 0, 0, tracking=-0.02)
    mark_w = 190
    gap = 44
    total = mark_w + gap + ww
    x0 = (w - total) / 2
    cy = h / 2 - (28 if tagline else 0)
    body += mark(x0 + mark_w / 2, cy, mark_w, glyph=glyph)
    word, _ = text_path("outswitch", "semibold", size, x0 + mark_w + gap, cy + xh / 2,
                        tracking=-0.02, fill=glyph)
    body += word
    if tagline:
        t, _ = text_path("Tamper-resistant distraction blocking for Android, "
                         "controlled from your desktop.",
                         "regular", 26, w / 2, cy + mark_w / 2 + 70, fill=muted,
                         anchor="middle")
        body += t
    return svg(w, h, body, "outswitch — tamper-resistant distraction blocking")


# --- Android vector drawables -------------------------------------------------
def vector_drawable(view, scale_w, color_glyph, color_slash, comment):
    s = scale_w / MW
    tx, ty = view / 2 - MCX * s, view / 2 - MCY * s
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
            android:fillColor="{color_glyph}"
            android:pathData="{GLYPHS}" />
        <path
            android:fillColor="{color_slash}"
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


def write(rel, text):
    path = os.path.join(OUT, rel)
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w") as f:
        f.write(text)
    return path


def main():
    for d in ("svg", "png", "android", "linux", "windows"):
        shutil.rmtree(os.path.join(OUT, d), ignore_errors=True)

    # Master SVGs
    S = {}
    S["icon"] = write("svg/icon.svg", tile(1024))
    S["icon-square"] = write("svg/icon-square.svg", tile(1024, radius=0))
    S["icon-round"] = write("svg/icon-round.svg", tile(1024, round_=True, mark_frac=0.56))
    S["mark"] = write("svg/mark.svg", svg(MW + 40, MH + 40, mark((MW + 40) / 2, (MH + 40) / 2, MW)))
    S["mark-on-light"] = write("svg/mark-on-light.svg",
                               svg(MW + 40, MH + 40, mark((MW + 40) / 2, (MH + 40) / 2, MW, glyph=INK)))
    S["mark-mono"] = write("svg/mark-mono.svg",
                           svg(MW + 40, MH + 40, mark((MW + 40) / 2, (MH + 40) / 2, MW,
                                                      glyph="currentColor", slash="currentColor")))
    S["lockup-dark"] = write("svg/lockup-on-dark.svg", lockup("dark"))
    S["lockup-light"] = write("svg/lockup-on-light.svg", lockup("light"))
    S["banner-dark"] = write("svg/banner-dark.svg", banner("dark"))
    S["banner-light"] = write("svg/banner-light.svg", banner("light"))
    S["social"] = write("svg/social-preview.svg", banner("dark", 1280, 640))

    jobs = []

    def job(key, rel, w, h=None):
        p = os.path.join(OUT, rel)
        os.makedirs(os.path.dirname(p), exist_ok=True)
        jobs.append({"svg": S[key], "png": p, "w": w, "h": h or w})
        return p

    # Generic PNGs
    for n in (16, 24, 32, 48, 64, 128, 256, 512, 1024):
        job("icon", f"png/icon-{n}.png", n)
    job("banner-dark", "png/banner-dark.png", 1280 * 2, 400 * 2)
    job("banner-light", "png/banner-light.png", 1280 * 2, 400 * 2)
    job("social", "png/social-preview.png", 1280, 640)

    # Linux (freedesktop hicolor theme)
    for n in (16, 22, 24, 32, 48, 64, 128, 256, 512):
        job("icon", f"linux/hicolor/{n}x{n}/apps/outswitch.png", n)
    os.makedirs(os.path.join(OUT, "linux/hicolor/scalable/apps"), exist_ok=True)
    shutil.copyfile(S["icon"], os.path.join(OUT, "linux/hicolor/scalable/apps/outswitch.svg"))

    # Windows .ico layers
    tmp = tempfile.mkdtemp()
    ico_layers = []
    for n in (16, 20, 24, 32, 40, 48, 64, 256):
        p = os.path.join(tmp, f"ico-{n}.png")
        jobs.append({"svg": S["icon"], "png": p, "w": n, "h": n})
        ico_layers.append(p)

    # Android: legacy launcher PNGs + Play Store icon
    dens = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
    for d, n in dens.items():
        job("icon", f"android/res/mipmap-{d}/ic_launcher.png", n)
        job("icon-round", f"android/res/mipmap-{d}/ic_launcher_round.png", n)
    job("icon-square", "android/playstore-icon-512.png", 512)

    jf = os.path.join(tmp, "jobs.json")
    json.dump(jobs, open(jf, "w"))
    subprocess.run(["node", os.path.join(HERE, "render.js"), jf], check=True)
    os.makedirs(os.path.join(OUT, "windows"), exist_ok=True)
    subprocess.run(["convert", *ico_layers, os.path.join(OUT, "windows/outswitch.ico")], check=True)
    shutil.rmtree(tmp)

    # Android: adaptive icon (API 26+) with themed monochrome layer (API 33+)
    write("android/res/mipmap-anydpi-v26/ic_launcher.xml", ADAPTIVE)
    write("android/res/mipmap-anydpi-v26/ic_launcher_round.xml", ADAPTIVE)
    # 108dp canvas; mark sized to stay inside the 66dp safe zone.
    write("android/res/drawable/ic_launcher_foreground.xml",
          vector_drawable(108, 52, "#FF" + PAPER[1:], "#FF" + SIGNAL[1:], "Adaptive icon foreground."))
    write("android/res/drawable/ic_launcher_monochrome.xml",
          vector_drawable(108, 52, "#FFFFFFFF", "#FFFFFFFF", "Themed icon layer (Android 13+); system tints it."))
    # Status-bar icon for the SyncService / break-glass notifications: flat white.
    write("android/res/drawable/ic_stat_outswitch.xml",
          vector_drawable(24, 21, "#FFFFFFFF", "#FFFFFFFF", "Notification small icon."))
    write("android/res/values/ic_launcher_background.xml",
          '<?xml version="1.0" encoding="utf-8"?>\n<!-- Generated by tools/brand/build.py -->\n'
          f'<resources>\n    <color name="ic_launcher_background">{INK}</color>\n'
          f'    <color name="brand_ink">{INK}</color>\n'
          f'    <color name="brand_paper">{PAPER}</color>\n'
          f'    <color name="brand_signal">{SIGNAL}</color>\n</resources>\n')
    print("brand assets written to", OUT)


if __name__ == "__main__":
    main()
