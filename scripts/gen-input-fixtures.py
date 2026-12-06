#!/usr/bin/env python3
"""Regenerate the input-shape fixtures: an oversized photo and a 3-page PDF."""
import os
from PIL import Image, ImageDraw

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, "build")
os.makedirs(OUT, exist_ok=True)

# 4000x3000 with no DPI metadata: the default 150 dpi would upscale it to 6667 px without the cap
im = Image.new("RGB", (4000, 3000), "white")
d = ImageDraw.Draw(im)
for y in range(200, 2800, 90):
    d.rectangle([300, y, 3700, y + 34], fill="black")
    d.rectangle([300, y + 44, 3200, y + 62], fill=(60, 60, 60))
im.save(os.path.join(OUT, "big-photo.png"))

import pypdf
w = pypdf.PdfWriter()
for _ in range(3):
    w.append(os.path.join(ROOT, "fixtures", "sample.pdf"))
w.write(os.path.join(ROOT, "fixtures", "multi-page.pdf"))
print("wrote build/big-photo.png and fixtures/multi-page.pdf (3 pages)")
