"""Draws a made-up usage page, dated now, for Apple's reviewers to try Demeter with.

Run it on the day you submit, because Demeter ignores resets that have passed:
    python3 docs/app-store/make_review_sample.py        (needs Pillow)
"""
from datetime import datetime, timedelta
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

now = datetime.now().astimezone()
reset = now + timedelta(days=6)
page = Image.new("RGB", (1206, 2622), "white")
draw = ImageDraw.Draw(page)


def text(x, y, words, size, color="black"):
    draw.text((x, y), words, color, ImageFont.truetype("/System/Library/Fonts/Helvetica.ttc", size))


text(80, 260, "SAMPLE PAGE, MADE-UP NUMBERS", 34, "gray")
text(80, 340, "Claude", 72)
text(80, 520, "Weekly limits", 52)
text(80, 680, "All models", 46)
draw.rounded_rectangle((80, 760, 1126, 784), 12, "lightgray")
draw.rounded_rectangle((80, 760, 80 + 1046 * 28 // 100, 784), 12, "gray")
text(940, 684, "28% used", 42)  # on the label's row, as on the real page
text(80, 820, f"Resets {reset:%a} {reset:%I:%M %p}".replace(" 0", " "), 42, "gray")

exif = Image.Exif()
exif.get_ifd(0x8769).update({0x9003: now.strftime("%Y:%m:%d %H:%M:%S"), 0x9011: now.strftime("%z")[:3] + ":" + now.strftime("%z")[3:]})
target = Path(__file__).with_name("review-sample.png")
page.save(target, exif=exif)
print(f"Wrote {target}: 72% left, resets {reset:%A %b %d}")
