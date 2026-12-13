"""
Draws the watch app's launcher icons (watch/Navigate/Resources/icon_60x60.png and
icon_30x30.png) from the phone app's icon: the white arrow of
android/app/src/main/res/drawable/ic_launcher_foreground.xml on its teal background,
cut to a circle like the phone's round launcher icon.

The watch packer keeps the top 2 bits of each channel (ABGR2222), so every pixel is
written already on that grid: the PNGs show exactly what the watch draws. Colours are
snapped to a few teal-to-white shades, not channel by channel, so the arrow's edges
stay free of off-colour pixels.

Usage: python3 tools/watch_icon/make_watch_icons.py
"""
from pathlib import Path

from PIL import Image, ImageDraw

RESOURCES = Path(__file__).resolve().parents[2] / "watch" / "Navigate" / "Resources"
SIZES = (60, 30)
SUPERSAMPLE = 16

# From the Android adaptive icon: a 108 x 108 viewport whose round mask shows the
# middle 72 units.
VIEWPORT = 108
MASK = 72
BACKGROUND = (0x00, 0x83, 0x8F)
ARROW_COLOUR = (0xFF, 0xFF, 0xFF)
ARROW = [(54, 30), (74, 76), (54, 66), (34, 76)]

LEVELS = 4                 # 2 bits per channel
STEP = 255 / (LEVELS - 1)  # 85


# Teal to white on the 2-bit grid.
SHADES = [(0, 170, 170), (85, 170, 170), (170, 255, 255), (255, 255, 255)]


def to_2bit_grid(v: int) -> int:
    """Nearest of 0, 85, 170, 255: the packer's truncation then keeps it as is."""
    return round(round(v / STEP) * STEP)


def nearest_shade(rgb: tuple) -> tuple:
    return min(SHADES, key=lambda c: sum((a - b) ** 2 for a, b in zip(c, rgb)))


def draw(size: int) -> Image.Image:
    big = size * SUPERSAMPLE
    scale = big / MASK
    offset = (VIEWPORT - MASK) / 2
    img = Image.new("RGBA", (big, big), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    d.ellipse((0, 0, big - 1, big - 1), fill=BACKGROUND + (255,))
    d.polygon([((x - offset) * scale, (y - offset) * scale) for x, y in ARROW], fill=ARROW_COLOUR + (255,))
    small = img.resize((size, size), Image.Resampling.BOX)
    small.putdata([nearest_shade((r, g, b)) + (to_2bit_grid(a),) for r, g, b, a in small.getdata()])
    return small


if __name__ == "__main__":
    for s in SIZES:
        out = RESOURCES / f"icon_{s}x{s}.png"
        draw(s).save(out)
        print(out)
