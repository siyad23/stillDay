"""Usage: python scripts/make-desktop-icon.py desktop/src/main/resources

Render Stillday's Android launcher vector (app/src/main/res/drawable/ic_launcher.xml) to PNG and ICO."""
import sys
from PIL import Image, ImageDraw
out = sys.argv[1]
S = 1024
x0, span = 14.0, 80.0  # viewport window shown (Android adaptive-icon safe zone plus a margin)
def p(v): return (v - x0) / span * S
img = Image.new("RGBA", (S, S), (0, 0, 0, 0))
d = ImageDraw.Draw(img)
d.rounded_rectangle([0, 0, S - 1, S - 1], radius=int(S * 0.22), fill="#E9EEE7")
w = 6 / span * S
for y, x2 in ((38, 78), (54, 66), (70, 52)):
    d.line([(p(30), p(y)), (p(x2), p(y))], fill="#536F5E", width=int(w))
    for x in (30, x2):
        d.ellipse([p(x) - w / 2, p(y) - w / 2, p(x) + w / 2, p(y) + w / 2], fill="#536F5E")
d.ellipse([p(77 - 9), p(71 - 9), p(77 + 9), p(71 + 9)], fill="#536F5E")
img.resize((256, 256), Image.LANCZOS).save(out + "/stillday.png")
img.resize((256, 256), Image.LANCZOS).save(out + "/stillday.ico", sizes=[(16, 16), (24, 24), (32, 32), (48, 48), (64, 64), (128, 128), (256, 256)])
