# outswitch — Brand & Icon Guide

<p align="center"><img src="../assets/brand/svg/icon.svg" width="160" alt="outswitch app icon"></p>

## The Mark

**O / S**, with a power symbol inside the O and one orange slash between the letters. The O is a power button and the slash is the switch: *out / switch*. The slash is the only coloured element and always stays orange, except in single-colour uses.

The letters are a clean vector trace of the original artwork (`assets/brand/source/original.jpg`). The slash is redrawn as an exact parallelogram, and the power symbol is redrawn as true geometry (a 280° ring plus a bar, with round caps). All of this lives in `tools/brand/geometry.json`.

## Colours

| Token | Hex | Use |
| :--- | :--- | :--- |
| **Ink** | `#131416` | Icon background, glyphs on light surfaces, app dark theme surface |
| **Paper** | `#F2F2F0` | Glyphs and text on dark surfaces |
| **Signal** | `#DE5C0C` | The slash only, plus accents for destructive/loosening actions in the UI (unlock, break-glass) |

On Android these are exported as `@color/brand_ink`, `@color/brand_paper`, `@color/brand_signal`. Use Signal sparingly: it means "this weakens something" and should not be decoration.

## Typography

- **Wordmark:** `outswitch`, always lowercase, **Montserrat Bold**, tracking −1%. In the lockup, the O/S letters are 1.2× the wordmark's ascender height, both share a centre line, and the gap after the S is ⅓ of the letter height. In the SVGs the wordmark is outlined, so it renders without the font.
- **Taglines & UI:** Montserrat Medium/Regular. Montserrat is SIL Open Font License and is vendored in `tools/brand/fonts/`.

## Variants

| File (`assets/brand/svg/`) | When to use |
| :--- | :--- |
| `icon.svg` | App icon: Ink rounded tile (22% corner radius) with the mark. Default everywhere an icon is needed. |
| `icon-small.svg` | Same tile without the power symbol and with a slightly larger mark. Used automatically for every raster ≤ 40 px, where the power symbol would turn into a smudge. |
| `icon-square.svg` | Full-bleed square, for stores that apply their own mask (Google Play). |
| `icon-round.svg` / `icon-round-small.svg` | Circular tile (Android legacy round launcher), full and small versions. |
| `mark.svg` | Mark alone, transparent, Paper glyphs. On dark backgrounds. |
| `mark-on-light.svg` | Mark alone, transparent, Ink glyphs. On light backgrounds. |
| `mark-mono.svg` | Single colour (`currentColor`). For tray icons, notification icons, Android themed icons, print/emboss. |
| `lockup-on-dark.svg` / `lockup-on-light.svg` | Mark + wordmark, horizontal. Docs, website header, About screen. |
| `banner-dark.svg` / `banner-light.svg` | README header; GitHub switches by colour scheme. |
| `social-preview.svg` (+ `png/social-preview.png`, 1280×640) | GitHub repository **Settings → Social preview**. Upload this manually. |

## Platform Map

| Platform | Asset | Goes to |
| :--- | :--- | :--- |
| **Android** adaptive icon (API 26+) | `android/res/mipmap-anydpi-v26/`, `drawable/ic_launcher_foreground.xml`, `values/ic_launcher_background.xml` | Copy `assets/brand/android/res/*` into `android/app/src/main/res/` |
| Android themed icon (API 33+) | `drawable/ic_launcher_monochrome.xml` | Same; referenced by the adaptive icon |
| Android legacy launcher (API 30 devices with old launchers) | `mipmap-*dpi/ic_launcher.png`, `ic_launcher_round.png` | Same |
| Android notifications (`SyncService`, break-glass) | `drawable/ic_stat_outswitch.xml` (flat white, 24dp, no power symbol) | Same; pass to `NotificationCompat.Builder.setSmallIcon()` |
| Google Play listing (if ever) | `android/playstore-icon-512.png` | Play Console |
| **Windows** `outswitch.exe` | `windows/outswitch.ico` (16–256 px) | Embed as the exe resource (e.g. `go-winres` / `rsrc`, or Wails `build/windows/icon.ico`) |
| **Linux** | `linux/hicolor/<size>/apps/outswitch.png` + `scalable/apps/outswitch.svg` | Install to `/usr/share/icons/hicolor/` (or `~/.local/share/icons/hicolor/`); `.desktop` file uses `Icon=outswitch` |
| Wails GUI (future) | `png/icon-1024.png` | `desktop/gui/build/appicon.png` |
| Generic | `png/icon-{16…1024}.png` | Anything else |

The Android adaptive foreground sizes the mark to 52dp wide on the 108dp canvas, inside the 66dp safe zone, so it survives every launcher mask (circle, squircle, teardrop).

## Usage Rules

- **Clear space:** keep at least the slash's width (≈ 12% of the mark width) empty on every side.
- **Minimum size:** 16 px for the icon (the small variant), 48 px for the full mark with the power symbol, 140 px wide for the lockup.
- **Don't** recolour the slash, recolour the glyphs to anything but Ink, Paper or a mono colour, add shadows/gradients/outlines, rotate the mark, or rebuild the wordmark in another typeface.
- On photos or busy backgrounds, use `icon.svg` (the tile) rather than the bare mark.

## Regenerating

Edit `tools/brand/build.py` (layout, colours) or `tools/brand/geometry.json` (shape), then:

```bash
pip install fonttools
python3 tools/brand/build.py
```

Needs Node + Playwright/Chromium (rasterizing) and ImageMagick `convert` (`.ico`). Every file under `assets/brand/` except `source/` is regenerated; don't hand-edit them.
