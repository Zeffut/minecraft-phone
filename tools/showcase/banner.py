# Bannière et visuel principal Modrinth : python3 banner.py <dossier screenshots> <sortie>
import sys, os
from PIL import Image, ImageDraw, ImageFilter, ImageFont
SRC, OUT = sys.argv[1], sys.argv[2]
FONTS = os.path.join(os.path.dirname(__file__), "../../common/src/main/resources/assets/mcphone/fonts")
ICON = os.path.join(os.path.dirname(__file__), "../../common/src/main/resources/assets/mcphone/icon.png")
F = lambda w, s: ImageFont.truetype(os.path.join(FONTS, f"inter_{w}.ttf"), s)
os.makedirs(OUT, exist_ok=True)

def phone(name, h):
    scr = Image.open(os.path.join(SRC, "ecran", name + ".png")).convert("RGBA")
    w = round(h * scr.width / scr.height)
    scr = scr.resize((w, h), Image.LANCZOS)
    b = round(h * 0.022); r = round(h * 0.085)
    out = Image.new("RGBA", (w + 2 * b, h + 2 * b), (0, 0, 0, 0))
    d = ImageDraw.Draw(out)
    d.rounded_rectangle([0, 0, out.width - 1, out.height - 1], r + b, fill=(14, 14, 16, 255))
    d.rounded_rectangle([1, 1, out.width - 2, out.height - 2], r + b, outline=(90, 90, 96, 255), width=2)
    m = Image.new("L", (w, h), 0); ImageDraw.Draw(m).rounded_rectangle([0, 0, w - 1, h - 1], r, fill=255)
    out.paste(scr, (b, b), m)
    return out

def shadow(img, blur, off, alpha=150):
    s = Image.new("RGBA", (img.width + blur * 4, img.height + blur * 4), (0, 0, 0, 0))
    a = img.split()[3].point(lambda v: alpha if v > 0 else 0)
    s.paste((0, 0, 0, 255), (blur * 2, blur * 2), a)
    return s.filter(ImageFilter.GaussianBlur(blur)), off

def compose(W, H, title_size, phones, fname, sub=True, phone_h=.74, center=.77):
    bg = Image.open(os.path.join(SRC, "hero-coucher-de-soleil.png")).convert("RGB")
    sc = max(W / bg.width, H / bg.height)
    bg = bg.resize((round(bg.width * sc), round(bg.height * sc)), Image.LANCZOS)
    bg = bg.crop((0, 0, W, H)).convert("RGBA")
    grad = Image.new("RGBA", (W, H))
    gd = ImageDraw.Draw(grad)
    for x in range(W):
        a = int(215 * max(0, 1 - x / (W * 0.62)) ** 1.3)
        gd.line([(x, 0), (x, H)], fill=(18, 12, 28, a))
    bg = Image.alpha_composite(bg, grad)
    d = ImageDraw.Draw(bg)
    pad = round(H * 0.11)
    icon = Image.open(ICON).convert("RGBA").resize((round(title_size * 1.25),) * 2, Image.NEAREST)
    y = round(H * 0.5 - title_size * (1.9 if sub else 0.9))
    bg.alpha_composite(icon, (pad, y))
    d.text((pad + icon.width + round(title_size * .35), y + icon.height // 2), "Minecraft Phone", font=F(700, title_size), fill="white", anchor="lm")
    y += icon.height + round(title_size * .45)
    if sub:
        d.text((pad, y), "A real smartphone in your player's hand", font=F(600, round(title_size * .42)), fill=(255, 226, 236))
        y += round(title_size * .75)
        chips = ["Messages", "Calls", "Video Call", "Camera", "Music", "Bank", "GPS"]
        x = pad; f = F(600, round(title_size * .26))
        ov = Image.new("RGBA", bg.size, (0, 0, 0, 0)); od = ImageDraw.Draw(ov)
        for c in chips:
            tw = d.textlength(c, font=f); ph = round(title_size * .48)
            od.rounded_rectangle([x, y, x + tw + ph, y + ph], ph // 2, fill=(255, 255, 255, 45), outline=(255, 255, 255, 120), width=2)
            x += tw + ph + round(title_size * .14)
        bg.alpha_composite(ov); d = ImageDraw.Draw(bg)
        x = pad
        for c in chips:
            tw = d.textlength(c, font=f); ph = round(title_size * .48)
            d.text((x + ph / 2, y + ph / 2), c, font=f, fill="white", anchor="lm")
            x += tw + ph + round(title_size * .14)
        y += round(title_size * .8)
        d.text((pad, y), "100% client-side · Singleplayer and any server · Fabric and NeoForge 26.1 to 26.4", font=F(400, round(title_size * .24)), fill=(235, 225, 240))
    ph_h = round(H * phone_h)
    cx = round(W * center)
    imgs = [phone(n, round(ph_h * sc)) for n, sc, dy in phones]
    order = list(range(len(imgs)))
    mid = len(imgs) // 2
    order.sort(key=lambda i: -abs(i - mid))  # côtés d'abord, centre au-dessus
    for i in order:
        p = imgs[i]; dy = phones[i][2]
        x = cx - p.width // 2 + round((i - mid) * imgs[mid].width * 0.62)
        yy = (H - p.height) // 2 + round(H * dy)
        s_, _ = shadow(p, round(H * .02), 0)
        bg.alpha_composite(s_, (x - round(H * .04), yy - round(H * .03)))
        bg.alpha_composite(p, (x, yy))
    bg.convert("RGB").save(os.path.join(OUT, fname), optimize=True)
    print("ok", fname)

compose(1920, 1080, 80, [("zoom-messages-conversation", .92, .03), ("zoom-accueil", 1.0, 0), ("zoom-musique-lecteur", .92, .03)], "visuel-principal-1920x1080.png", phone_h=.66, center=.76)
compose(1920, 640, 72, [("zoom-messages-conversation", .92, .11), ("zoom-accueil", 1.0, .09), ("zoom-musique-lecteur", .92, .11)], "banniere-1920x640.png", phone_h=.84, center=.745)
