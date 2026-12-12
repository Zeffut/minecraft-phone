# Pochette factice pour « Musique du PC » (dégradé coucher de soleil + pétales).
import sys, random, math
from PIL import Image, ImageDraw, ImageFilter
S = 512
im = Image.new("RGB", (S, S))
d = ImageDraw.Draw(im)
for y in range(S):
    t = y / S
    c = (int(255 * (1 - t) + 120 * t), int(150 * (1 - t) + 60 * t), int(170 * (1 - t) + 140 * t))
    d.line([(0, y), (S, y)], fill=c)
d.ellipse([S * .3, S * .38, S * .7, S * .78], fill=(255, 214, 150))
d.rectangle([0, S * .62, S, S], fill=(70, 40, 90))
random.seed(4)
for _ in range(40):
    x, y, r = random.random() * S, random.random() * S * .7, random.randint(6, 14)
    d.ellipse([x - r, y - r * .6, x + r, y + r * .6], fill=(255, 190, 215))
im = im.filter(ImageFilter.SMOOTH)
im.save(sys.argv[1])
