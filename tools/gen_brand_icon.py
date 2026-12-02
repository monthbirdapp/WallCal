#!/usr/bin/env python3
"""Render the Monthbird mark to PNG from the same geometry as the app icon.

Source of truth: app-wall/src/main/res/drawable/ic_launcher_foreground.xml
(108dp viewport) and @color/ic_launcher_background (#3E5A4B).

Outputs:
  design/monthbird-avatar-512.png   GitHub org avatar (circle-cropped by GitHub)
  design/monthbird-avatar-1024.png  store / press use
  ../MonthbirdSite/public/assets/icon-180.png   apple-touch-icon
  ../MonthbirdSite/public/assets/favicon-32.png favicon

Run from the repo root: python tools/gen_brand_icon.py
"""
import pathlib

from PIL import Image, ImageDraw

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


def main():
    design = ROOT / "design"
    assets = ROOT.parent / "MonthbirdSite" / "public" / "assets"
    design.mkdir(exist_ok=True)
    assets.mkdir(parents=True, exist_ok=True)

    render(512).save(design / "monthbird-avatar-512.png", optimize=True)
    render(1024).save(design / "monthbird-avatar-1024.png", optimize=True)
    render(180).save(assets / "icon-180.png", optimize=True)
    render(32).save(assets / "favicon-32.png", optimize=True)

    print("wrote design/monthbird-avatar-512.png, design/monthbird-avatar-1024.png,")
    print("      ../MonthbirdSite/public/assets/icon-180.png, favicon-32.png")


if __name__ == "__main__":
    main()
