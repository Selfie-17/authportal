"""Generate only artificial, raster-only test pages on ruled paper."""
from pathlib import Path
import random
from PIL import Image, ImageDraw, ImageFont

LINES = [
    ["Stack operations", "Aim: Test push and pop.", "Push 5, then push 8.", "Top value = 8"],
    ["Observation", "Pop returns 8.", "The remaining value is 5.", "Last in, first out."],
]


def create(path, repeats=1):
    rng = random.Random(28)
    pages = []
    for lines in LINES * repeats:
        paper = Image.new("RGB", (1250, 810), "#fffef8")
        draw = ImageDraw.Draw(paper)
        for y in range(110, 810, 98):
            draw.line((0,y,1250,y), fill="#b6cee2", width=2)
        draw.line((100,0,100,810), fill="#e4a9a9", width=2)
        for i, line in enumerate(lines):
            x, y = 143, 199 + i*98
            font = ImageFont.truetype("/usr/share/fonts/truetype/noto/NotoSans-Italic.ttf", 63 if not i else 52)
            for ch in line:
                glyph = Image.new("RGBA", (100,115))
                ImageDraw.Draw(glyph).text((15,81), ch, font=font, anchor="ls", fill="#1a3b78")
                glyph = glyph.rotate(rng.uniform(-6,6), resample=Image.Resampling.BICUBIC)
                paper.paste(glyph, (int(x)-15,y-81+rng.randint(-3,3)), glyph)
                x += font.getlength(ch)+rng.uniform(-1,2)
            if not i:
                draw.line((140,y+14,int(x),y+10),fill="#1a3b78",width=3)
        pages.append(paper)
    pages[0].save(path, "PDF", resolution=150, save_all=True, append_images=pages[1:])


if __name__ == "__main__":
    import sys
    create(Path(sys.argv[1]))
