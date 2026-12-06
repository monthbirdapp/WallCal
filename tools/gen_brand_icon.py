#!/usr/bin/env python3
"""Render the Monthbird mark to PNG from the same geometry as the app icon.

Source of truth: app-wall/src/main/res/drawable/ic_launcher_foreground.xml
(108dp viewport) and @color/ic_launcher_background (#3E5A4B).

Outputs:
  design/monthbird-avatar-512.png   GitHub org avatar (circle-cropped by GitHub)
  design/monthbird-avatar-1024.png  store / press use
  ../MonthbirdSite/public/assets/icon-180.png   apple-touch-icon
  ../MonthbirdSite/public/assets/favicon-32.png favicon
  app-wall/src/main/res/drawable-nodpi/splash_logo.png  cold-start splash
            (icon + wordmark on transparency; the theme lays it on Sage)

Run from the repo root: python tools/gen_brand_icon.py
"""
import pathlib

from PIL import Image, ImageDraw, ImageFont

ROOT = pathlib.Path(__file__).resolve().parent.parent
SAGE = (62, 90, 75, 255)        # #3E5A4B
PAPER = (244, 242, 237, 255)    # #F4F2ED
CELL = (201, 196, 184, 255)     # #C9C4B8

SS = 4  # supersample factor for smooth edges


def render(size: int) -> Image.Image:
    S = size * SS
    k = S / 108.0
    img = Image.new("RGBA", (S, S), SAGE)
    d = ImageDraw.Draw(img)

    def rrect(x0, y0, x1, y1, r, fill):
        d.rounded_rectangle(
            [x0 * k, y0 * k, x1 * k, y1 * k], radius=r * k, fill=fill
        )

    # hanger tabs
    rrect(34, 24, 41.5, 36.5, 2.5, PAPER)
    rrect(69, 24, 76.5, 36.5, 2.5, PAPER)
    # paper
    rrect(23, 30, 85, 84, 7, PAPER)
    # header band
    d.rectangle([23 * k, 46 * k, 85 * k, 55 * k], fill=SAGE)
    # day cells
    for x in (34, 50, 66):
        d.rectangle([x * k, 62 * k, (x + 9) * k, 70 * k], fill=CELL)
    for x in (34, 50):
        d.rectangle([x * k, 76 * k, (x + 9) * k, 84 * k], fill=CELL)
    # selected day
    cx, cy, r = 70.5 * k, 80 * k, 6 * k
    d.ellipse([cx - r, cy - r, cx + r, cy + r], fill=SAGE)

    return img.resize((size, size), Image.LANCZOS)


def render_splash(size: int) -> Image.Image:
    """The cold-start splash: the mark above the wordmark, transparent bg.

    The theme's windowBackground lays this on Sage, and the Compose splash
    draws the identical PNG at the identical centre, so the handoff from the
    static background to the breathing composition has no jump.
    """
    SS2 = 2  # supersample
    S = size * SS2
    img = Image.new("RGBA", (S, S), (0, 0, 0, 0))

    # The mark, centred horizontally, its centre above the canvas centre.
    mark = render(size * 45 // 100)
    mx = (S - mark.width) // 2
    my = int(S * 0.42) - mark.height // 2
    img.alpha_composite(mark, (mx, my))

    d = ImageDraw.Draw(img)
    # A bold sans the wall and a phone both have; absence falls back to the
    # default bitmap font rather than failing the build.
    for candidate in ("arialbd.ttf", "seguisb.ttf", "arial.ttf"):
        try:
            font = ImageFont.truetype(candidate, int(S * 0.085))
            break
        except OSError:
            font = ImageFont.load_default()
    text = "Monthbird"
    tw = d.textlength(text, font=font)
    tx = (S - tw) / 2
    ty = int(S * 0.66)
    d.text((tx, ty), text, font=font, fill=PAPER)
    return img.resize((size, size), Image.LANCZOS)


def main():
    design = ROOT / "design"
    assets = ROOT.parent / "MonthbirdSite" / "public" / "assets"
    design.mkdir(exist_ok=True)
    assets.mkdir(parents=True, exist_ok=True)

    render(512).save(design / "monthbird-avatar-512.png", optimize=True)
    render(1024).save(design / "monthbird-avatar-1024.png", optimize=True)
    render(180).save(assets / "icon-180.png", optimize=True)
    render(32).save(assets / "favicon-32.png", optimize=True)
    splash = ROOT / "app-wall" / "src" / "main" / "res" / "drawable-nodpi"
    splash.mkdir(parents=True, exist_ok=True)
    # 720 physical px: the layer-list draws it at intrinsic size, centred, and
    # this is the largest canvas whose *content* (mark + wordmark, ~52% of the
    # height) still fits the smallest panel on the bench (LX04, 800x480 px)
    # without cropping the wordmark.
    render_splash(720).save(splash / "splash_logo.png", optimize=True)

    print("wrote design/monthbird-avatar-512.png, design/monthbird-avatar-1024.png,")
    print("      ../MonthbirdSite/public/assets/icon-180.png, favicon-32.png,")
    print("      app-wall/.../drawable-nodpi/splash_logo.png")


if __name__ == "__main__":
    main()
