#!/usr/bin/env python3
"""Makes the launcher and store icons from docs/design/AppIcon-1024.png. Needs Pillow and numpy."""
import os
import numpy as np
from PIL import Image, ImageDraw, ImageFilter

root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
src = Image.open(f"{root}/docs/design/AppIcon-1024.png").convert("RGB")
res = f"{root}/app/src/main/res"

# Around the scroll, following its outline: everything outside is plain blue.
outline = [(96, 190), (118, 138), (190, 140), (200, 96), (262, 78), (520, 100), (770, 70), (818, 112), (838, 146), (880, 118), (916, 140),
           (918, 200), (880, 224), (836, 222), (820, 290), (752, 480), (788, 520), (782, 570), (748, 610), (754, 670), (800, 672), (842, 722), (878, 704),
           (918, 728), (918, 780), (880, 806), (838, 800), (820, 850), (780, 866), (610, 862), (590, 882), (530, 890), (500, 880), (340, 912), (280, 926),
           (236, 896), (226, 868), (180, 888), (146, 856), (142, 800), (176, 776), (206, 780), (190, 700), (194, 640), (214, 622), (196, 608), (222, 500), (276, 330), (276, 296),
           (220, 290), (184, 238), (124, 248)]
mask = Image.new("L", src.size, 0)
ImageDraw.Draw(mask).polygon(outline, fill=255)
keep = np.asarray(mask.filter(ImageFilter.MaxFilter(25))) > 0

# The blue behind it, as a smooth surface fitted to the blue pixels away from the scroll and the frame.
a = np.asarray(src).astype(float)
y, x = np.mgrid[0:1024, 0:1024] / 512.0 - 1
use = ~keep & (np.abs(x) < 0.9) & (np.abs(y) < 0.9) & (x * x + y * y < 1.45)
def basis(x, y): return np.stack([np.ones_like(x), x, y, x * x, x * y, y * y], -1)
coef = [np.linalg.lstsq(basis(x[use], y[use]), a[..., c][use], rcond=None)[0] for c in range(3)]
SIZE, ART = 432, 432 * 66 / 108 / (2 * 525 / 1024)   # the scroll's farthest point touches the 66 dp safe circle
yy, xx = (np.mgrid[0:SIZE, 0:SIZE] - SIZE / 2) / (ART / 2)
r = np.maximum(1, np.hypot(xx, yy) / 1.15)            # flat beyond the art, so the fit never runs away
bg = np.stack([basis(xx / r, yy / r) @ c for c in coef], -1).clip(0, 255).astype("uint8")
Image.fromarray(bg).save(f"{res}/mipmap-nodpi/ic_launcher_background.png", optimize=True)

fg = src.convert("RGBA"); fg.putalpha(mask.filter(ImageFilter.GaussianBlur(4)))
n = round(ART); art = fg.resize((n, n), Image.LANCZOS)
canvas = Image.new("RGBA", (SIZE, SIZE)); canvas.paste(art, ((SIZE - n) // 2,) * 2)
canvas.save(f"{res}/mipmap-nodpi/ic_launcher_foreground.png", optimize=True)

os.makedirs(f"{root}/docs/store/graphics", exist_ok=True)
src.resize((512, 512), Image.LANCZOS).save(f"{root}/docs/store/graphics/icon-512.png", optimize=True)

# A look at the result under a circle and a rounded square.
out = Image.new("RGB", (640, 320), "white")
full = Image.fromarray(bg).convert("RGBA"); full.alpha_composite(canvas)
seen = full.crop((72, 72, 360, 360))
for i, radius in enumerate((144, 60)):
    m = Image.new("L", (288, 288), 0); ImageDraw.Draw(m).rounded_rectangle((0, 0, 287, 287), radius, fill=255)
    out.paste(seen, (16 + i * 320, 16), m)
os.makedirs(f"{root}/build", exist_ok=True); out.save(f"{root}/build/icon-preview.png")
