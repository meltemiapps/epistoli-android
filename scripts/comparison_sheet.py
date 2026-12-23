#!/usr/bin/env python3
"""iPhone and Android store screens side by side: docs/store/screenshots/comparison-<phone|tablet>.jpg
   comparison_sheet.py phone|tablet <Roboto font>. Needs Pillow and the iPhone repo next to this one."""
import os, sys
from PIL import Image, ImageDraw, ImageFont
root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
kind = sys.argv[1]; font = ImageFont.truetype(sys.argv[2], 30)
ios = f"{root}/../epistoli-ios/docs/store/screenshots/{'iphone' if kind == 'phone' else 'ipad'}"; android = f"{root}/docs/store/screenshots/{kind}"
names = ["01-chats", "02-conversation", "03-my-code", "04-settings-backup", "05-welcome-back"]
H, GAP, TOP = 900, 24, 60
rows = []
for folder, label in ((ios, "iPhone" if kind == "phone" else "iPad"), (android, "Android")):
    ims = [Image.open(f"{folder}/{n}.png").convert("RGB") for n in names]
    rows.append((label, [i.resize((round(i.width * H / i.height), H), Image.LANCZOS) for i in ims]))
cell = max(i.width for _, r in rows for i in r)
sheet = Image.new("RGB", (GAP + (cell + GAP) * len(names), (H + TOP + GAP) * 2), "white"); d = ImageDraw.Draw(sheet)
for r, (label, ims) in enumerate(rows):
    y = r * (H + TOP + GAP); d.text((GAP, y + 12), label, "black", font)
    for c, i in enumerate(ims): sheet.paste(i, (GAP + c * (cell + GAP) + (cell - i.width) // 2, y + TOP))
sheet.save(f"{root}/docs/store/screenshots/comparison-{kind}.jpg", quality=88)
