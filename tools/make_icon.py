#!/usr/bin/env python3
"""Turn the generated green-screen icon art into Android launcher assets.

The image model renders on a pure chroma-key green background; this script
keys it out (with desaturation-based despill), trims, and exports every
density bucket plus an adaptive-icon foreground.
"""
import os

import numpy as np
from PIL import Image, ImageDraw, ImageFilter

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = os.path.join(ROOT, "app", "src", "main", "res")
SRC = os.path.join(ROOT, "tools", "src", "icon_raw.png")

DENSITIES = {"mdpi": 1.0, "hdpi": 1.5, "xhdpi": 2.0, "xxhdpi": 3.0, "xxxhdpi": 4.0}


def chroma_key(path):
    img = Image.open(path).convert("RGB")
    arr = np.asarray(img).astype(np.float32) / 255.0
    r, g, b = arr[..., 0], arr[..., 1], arr[..., 2]

    # How much greener than the strongest other channel -> how "background-like"
    keyness = g - np.maximum(r, b)
    alpha = np.clip((0.16 - keyness) / 0.16, 0.0, 1.0)
    # smooth step for softer edges
    alpha = alpha * alpha * (3 - 2 * alpha)

    # despill: never let green exceed the other channels on partially clear pixels
    spill_free_g = np.minimum(g, np.maximum(r, b) + 0.02)
    out = np.stack([r, spill_free_g, b], axis=-1)
    rgba = np.dstack([out, alpha])
    return Image.fromarray((np.clip(rgba, 0, 1) * 255).astype(np.uint8), "RGBA")


def trim(img, pad_ratio=0.04):
    bbox = img.split()[-1].getbbox()
    if bbox:
        img = img.crop(bbox)
    side = max(img.size)
    pad = int(side * pad_ratio)
    canvas = Image.new("RGBA", (side + 2 * pad, side + 2 * pad), (0, 0, 0, 0))
    canvas.paste(img, ((canvas.width - img.width) // 2, (canvas.height - img.height) // 2))
    return canvas


def gradient_bg(size, top=(255, 238, 214), bottom=(196, 221, 255)):
    img = Image.new("RGB", (size, size))
    d = ImageDraw.Draw(img)
    for y in range(size):
        t = y / max(1, size - 1)
        c = tuple(int(top[i] + (bottom[i] - top[i]) * t) for i in range(3))
        d.line([(0, y), (size, y)], fill=c)
    # soft warm blob behind the subject
    blob = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    bd = ImageDraw.Draw(blob)
    cx, cy, rr = size * 0.5, size * 0.46, size * 0.42
    bd.ellipse([cx - rr, cy - rr, cx + rr, cy + rr], fill=(255, 210, 150, 120))
    blob = blob.filter(ImageFilter.GaussianBlur(size * 0.08))
    img = Image.alpha_composite(img.convert("RGBA"), blob)
    return img


def rounded_mask(size, radius_ratio=0.22):
    m = Image.new("L", (size, size), 0)
    d = ImageDraw.Draw(m)
    d.rounded_rectangle([0, 0, size - 1, size - 1], radius=int(size * radius_ratio), fill=255)
    return m


def main():
    art = trim(chroma_key(SRC), 0.05)
    art.resize((512, 512), Image.LANCZOS).save(os.path.join(ROOT, "tools", "src", "icon_512.png"))

    for name, scale in DENSITIES.items():
        folder = os.path.join(RES, f"mipmap-{name}")
        os.makedirs(folder, exist_ok=True)

        # --- legacy launcher icon: gradient plate + art
        size = int(48 * scale)
        plate = gradient_bg(size)
        icon = art.resize((int(size * 0.80), int(size * 0.80)), Image.LANCZOS)
        layer = Image.new("RGBA", (size, size), (0, 0, 0, 0))
        layer.paste(icon, ((size - icon.width) // 2, int(size * 0.08)), icon)
        plate = Image.alpha_composite(plate, layer)
        plate.putalpha(rounded_mask(size, 0.23))
        plate.save(os.path.join(folder, "ic_launcher.png"))
        plate.save(os.path.join(folder, "ic_launcher_round.png"))

        # --- adaptive foreground: art at 62% inside a 108dp canvas
        fg_size = int(108 * scale)
        fg = Image.new("RGBA", (fg_size, fg_size), (0, 0, 0, 0))
        inner = art.resize((int(fg_size * 0.62), int(fg_size * 0.62)), Image.LANCZOS)
        fg.paste(inner, ((fg_size - inner.width) // 2, (fg_size - inner.height) // 2), inner)
        fg.save(os.path.join(folder, "ic_launcher_foreground.png"))
        print(f"  mipmap-{name}: legacy {size}px, foreground {fg_size}px")

    # adaptive icon xml
    anydpi = os.path.join(RES, "mipmap-anydpi-v26")
    os.makedirs(anydpi, exist_ok=True)
    xml = """<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@drawable/ic_launcher_background" />
    <foreground android:drawable="@mipmap/ic_launcher_foreground" />
</adaptive-icon>
"""
    for name in ("ic_launcher.xml", "ic_launcher_round.xml"):
        with open(os.path.join(anydpi, name), "w") as f:
            f.write(xml)

    drawable = os.path.join(RES, "drawable", "ic_launcher_background.xml")
    with open(drawable, "w") as f:
        f.write("""<?xml version="1.0" encoding="utf-8"?>
<shape xmlns:android="http://schemas.android.com/apk/res/android"
    android:shape="rectangle">
    <gradient
        android:angle="270"
        android:startColor="#FFEED6"
        android:endColor="#C4DDFF"
        android:type="linear" />
</shape>
""")
    print("done")


if __name__ == "__main__":
    main()
