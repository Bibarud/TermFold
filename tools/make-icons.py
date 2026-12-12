"""Builds the launcher icon layers from the source logo (tools/brand/logo-source.png).

The folded prompt source already has alpha. Package it at each Android density.

  - mipmap-*/ic_launcher_foreground.png: the mark, centred in the adaptive-icon safe zone
  - mipmap-*/ic_launcher_monochrome.png: the same silhouette in white, for themed icons
  - tools/brand/logo-mark.png: the transparent mark at full resolution (README, video)

The background layer is a solid colour (@color/icon_bg), so every launcher mask is filled edge
to edge with no frame.

    py -3 tools/make-icons.py
"""
import os

from PIL import Image

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SOURCE = os.path.join(ROOT, "tools", "brand", "logo-source.png")
RES = os.path.join(ROOT, "app", "src", "main", "res")

# Adaptive icon: a 108dp canvas, of which a 66dp circle is guaranteed visible under any mask.
DENSITIES = {"mdpi": 1.0, "hdpi": 1.5, "xhdpi": 2.0, "xxhdpi": 3.0, "xxxhdpi": 4.0}
CANVAS_DP = 108
MARK_DP = 54  # the mark's longest side; leaves breathing room inside the 66dp safe circle


def place(mark, canvas_px, mark_px):
    scale = mark_px / max(mark.size)
    resized = mark.resize((round(mark.width * scale), round(mark.height * scale)), Image.LANCZOS)
    canvas = Image.new("RGBA", (canvas_px, canvas_px), (0, 0, 0, 0))
    canvas.alpha_composite(resized, ((canvas_px - resized.width) // 2, (canvas_px - resized.height) // 2))
    return canvas


def main():
    source = Image.open(SOURCE).convert("RGBA")
    mark = source.crop(source.getbbox())
    place(mark, 320, 290).save(os.path.join(RES, "drawable-nodpi", "brand_mark.png"))
    place(mark, 512, 454).save(os.path.join(ROOT, "docs", "media", "logo.png"))
    mark.save(os.path.join(ROOT, "tools", "brand", "logo-mark.png"))
    white = Image.new("RGBA", mark.size, (255, 255, 255, 0))
    white.putalpha(mark.getchannel("A"))

    for density, factor in DENSITIES.items():
        folder = os.path.join(RES, f"mipmap-{density}")
        os.makedirs(folder, exist_ok=True)
        canvas = round(CANVAS_DP * factor)
        size = round(MARK_DP * factor)
        place(mark, canvas, size).save(os.path.join(folder, "ic_launcher_foreground.png"), optimize=True)
        place(white, canvas, size).save(os.path.join(folder, "ic_launcher_monochrome.png"), optimize=True)
        print(f"  mipmap-{density}: {canvas}px")


if __name__ == "__main__":
    main()
