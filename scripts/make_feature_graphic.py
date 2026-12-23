#!/usr/bin/env python3
"""Makes docs/store/graphics/feature-1024x500.png. Needs Pillow and numpy.
   make_feature_graphic.py <Roboto variable font, for example from an emulator's /system/fonts>"""
import os, sys
import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont
root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
W, H = 1024, 500
def font(size, weight):
    f = ImageFont.truetype(sys.argv[1], size); axes = f.get_variation_axes()
    f.set_variation_by_axes([weight if b"eight" in a["name"] else a["default"] for a in axes]); return f
# The Aegean background: deep blue with light from the top left.
y, x = np.mgrid[0:H, 0:W] / np.array([H, W]).reshape(2, 1, 1)
top, low, light = (np.array(c, float) for c in ((22, 84, 126), (10, 38, 74), (70, 150, 170)))
g = np.clip(1 - np.hypot((x - 0.12) * 1.4, y - 0.05) / 0.9, 0, 1)[..., None] ** 1.6
img = Image.fromarray(((top + (low - top) * y[..., None]) * (1 - 0.75 * g) + light * 0.75 * g).clip(0, 255).astype("uint8")).convert("RGBA")
icon = Image.open(f"{root}/docs/design/AppIcon-1024.png").convert("RGB").resize((300, 300), Image.LANCZOS)
m = Image.new("L", (1200, 1200), 0); ImageDraw.Draw(m).rounded_rectangle((0, 0, 1199, 1199), 268, fill=255); m = m.resize((300, 300), Image.LANCZOS)
shadow = Image.new("RGBA", (W, H)); shadow.paste((0, 0, 0, 120), (90, 112), m); img.alpha_composite(shadow.filter(ImageFilter.GaussianBlur(18)))
img.paste(icon, (90, 100), m)
d = ImageDraw.Draw(img)
d.text((446, 138), "Επιστολή", "white", font(100, 700))
d.text((450, 268), "Private family messenger", "white", font(42, 500))
d.text((450, 326), "Encrypted. No ads. No tracking.", (255, 255, 255, 255), font(32, 400))
img.convert("RGB").save(f"{root}/docs/store/graphics/feature-1024x500.png", optimize=True)
