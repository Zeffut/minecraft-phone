"""Génère l'atlas du téléphone (DA « Verre ») : common/src/main/resources/assets/mcphone/textures/phone/phone.png

Atlas 1024x1024 :
  - face avant  : x 0..480,   y 0..992  (bordure noire + écran d'accueil placeholder)
  - face arrière: x 512..992, y 0..992  (verre clair + bloc photo), dessinée vue de dos
  - tranche     : pixel uni autour de (1008, 8)
Usage : python3 tools/gen_phone_texture.py
"""
import io, os
import cairosvg
from PIL import Image

S = 2  # suréchantillonnage
W, H = 480, 992
OUT = os.path.join(os.path.dirname(__file__), "..", "common/src/main/resources/assets/mcphone/textures/phone/phone.png")

P = {
    'msg': 'M4 5h16v11H9l-5 4z',
    'tel': 'M6 3h3l2 5-2 1a11 11 0 0 0 6 6l1-2 5 2v3a2 2 0 0 1-2 2A17 17 0 0 1 4 5a2 2 0 0 1 2-2z',
    'ft': 'M3 7h12v10H3zM15 11l6-3v8l-6-3',
    'ct': 'M12 12a4 4 0 1 0 0-8 4 4 0 0 0 0 8zM4 21a8 8 0 0 1 16 0',
    'cam': 'M3 8h4l2-3h6l2 3h4v11H3zM12 17a4 4 0 1 0 0-8 4 4 0 0 0 0 8z',
    'gal': 'M3 4h18v16H3zM3 16l5-5 4 4 3-3 6 6',
    'soc': 'M12 20s-8-5-8-11a4.5 4.5 0 0 1 8-3 4.5 4.5 0 0 1 8 3c0 6-8 11-8 11z',
    'bank': 'M3 10h18M5 10v8M9.5 10v8M14.5 10v8M19 10v8M3 20h18M12 3l9 5H3z',
    'gps': 'M9 4l6 2 6-2v14l-6 2-6-2-6 2V6zM9 4v14M15 6v14',
    'note': 'M6 3h12v18H6zM9 8h6M9 12h6M9 16h4',
    'mus': 'M9 18V5l11-2v13M9 18a3 3 0 1 1-6 0 3 3 0 0 1 6 0zM20 16a3 3 0 1 1-6 0 3 3 0 0 1 6 0z',
    'set': 'M12 15a3 3 0 1 0 0-6 3 3 0 0 0 0 6zM12 2v3M12 19v3M2 12h3M19 12h3M4.9 4.9 7 7M17 17l2.1 2.1M4.9 19.1 7 17M17 7l2.1-2.1',
}
GRID = [('FaceTime', 'ft', '#30D158', '#fff'), ('Contacts', 'ct', '#8E8E93', '#fff'),
        ('Galerie', 'gal', '#FF9F0A', '#fff'), ('Social', 'soc', '#FF375F', '#fff'),
        ('Banque', 'bank', '#5E5CE6', '#fff'), ('GPS', 'gps', '#0A84FF', '#fff'),
        ('Notes', 'note', '#FFD60A', '#1C1C1E'), ('Réglages', 'set', '#636366', '#fff')]
DOCK = [('tel', '#34C759'), ('msg', '#34C759'), ('cam', '#48484A'), ('mus', '#FF453A')]


def icon(x, y, size, d, bg, fg):
    r = size * 0.25
    s = size * 0.56 / 24
    off = size * 0.22
    return (f'<rect x="{x}" y="{y}" width="{size}" height="{size}" rx="{r}" fill="{bg}"/>'
            f'<g transform="translate({x + off},{y + off}) scale({s})"><path d="{d}" fill="none" stroke="{fg}" '
            f'stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"/></g>')


def front_svg():
    bez = 14  # bordure
    sx, sy, sw, sh = bez, bez, W - 2 * bez, H - 2 * bez
    k = sw / 280  # échelle par rapport à la maquette (écran 280 px de large)
    o = []
    o.append(f'<rect width="{W}" height="{H}" fill="#1C1C1E"/>')
    o.append(f'<clipPath id="scr"><rect x="{sx}" y="{sy}" width="{sw}" height="{sh}" rx="{40 * k}"/></clipPath>')
    o.append('<g clip-path="url(#scr)">')
    o.append(f'<g transform="translate({sx},{sy}) scale({k})">')
    # Fond d'écran (ciel, soleil, collines, terre) — écran de 280 x {sh/k}
    eh = sh / k
    o.append(f'<rect width="280" height="{eh}" fill="#CFE6F7"/>')
    o.append(f'<rect x="222" y="{eh - 250}" width="30" height="30" fill="#FFE9A8"/>')
    o.append(f'<rect x="0" y="{eh - 150}" width="120" height="150" fill="#8CC96B"/>')
    o.append(f'<rect x="110" y="{eh - 120}" width="90" height="120" fill="#7DBE5C"/>')
    o.append(f'<rect x="190" y="{eh - 170}" width="90" height="170" fill="#8CC96B"/>')
    o.append(f'<rect x="0" y="{eh - 70}" width="280" height="70" fill="#9A7652"/>')
    # Barre d'état + Dynamic Island
    o.append('<text x="30" y="27" font-family="Inter" font-weight="600" font-size="12" fill="#1C1C1E">17:42</text>')
    o.append('<rect x="100" y="10" width="80" height="24" rx="12" fill="#000"/>')
    o.append('<g fill="#1C1C1E"><rect x="214" y="19" width="3" height="5" rx="1"/><rect x="219" y="17" width="3" height="7" rx="1"/>'
             '<rect x="224" y="15" width="3" height="9" rx="1"/><rect x="232" y="15" width="20" height="9" rx="2.5" fill="none" stroke="#1C1C1E" stroke-width="1"/>'
             '<rect x="234" y="17" width="14" height="5" rx="1.2"/></g>')
    # Widget GPS
    o.append('<rect x="14" y="50" width="252" height="76" rx="20" fill="#fff" fill-opacity="0.72"/>')
    o.append('<text x="28" y="72" font-family="Inter" font-weight="600" font-size="10" letter-spacing="0.6" fill="#0A84FF">GPS</text>')
    o.append('<text x="28" y="94" font-family="Inter" font-weight="600" font-size="17" fill="#1C1C1E">Plaines</text>')
    o.append('<text x="28" y="112" font-family="Inter" font-weight="500" font-size="11" fill="#3A3A3F">X 128 · Y 64 · Z −340</text>')
    # Grille d'apps 4 x 2
    cw = 252 / 4
    for i, (name, ic, bg, fg) in enumerate(GRID):
        cx = 14 + cw * (i % 4) + cw / 2
        y = 144 + (i // 4) * 84
        o.append(icon(cx - 26, y, 52, P[ic], bg, fg))
        o.append(f'<text x="{cx}" y="{y + 68}" text-anchor="middle" font-family="Inter" font-weight="500" font-size="10.5" fill="#1C1C1E">{name}</text>')
    # Dock
    dy = eh - 20 - 72
    o.append(f'<rect x="10" y="{dy}" width="260" height="72" rx="28" fill="#fff" fill-opacity="0.55"/>')
    for i, (ic, bg) in enumerate(DOCK):
        cx = 10 + 260 / 4 * i + 260 / 8
        o.append(icon(cx - 26, dy + 10, 52, P[ic], bg, '#fff'))
    # Barre d'accueil
    o.append(f'<rect x="90" y="{eh - 12}" width="100" height="4" rx="2" fill="#1C1C1E"/>')
    o.append('</g></g>')
    return f'<svg xmlns="http://www.w3.org/2000/svg" width="{W}" height="{H}" viewBox="0 0 {W} {H}">{"".join(o)}</svg>'


def back_svg():
    # Vue de dos : le bloc photo est en haut à GAUCHE quand on regarde le dos.
    o = [f'<defs><linearGradient id="g" x1="0" y1="0" x2="1" y2="1">'
         f'<stop offset="0" stop-color="#F4F4F7"/><stop offset="0.55" stop-color="#E3E4E9"/><stop offset="1" stop-color="#D6D7DD"/></linearGradient>'
         f'<radialGradient id="lens" cx="0.4" cy="0.35" r="0.7"><stop offset="0" stop-color="#3A4A5E"/><stop offset="0.6" stop-color="#101418"/><stop offset="1" stop-color="#050607"/></radialGradient></defs>',
         f'<rect width="{W}" height="{H}" fill="url(#g)"/>',
         # reflet du verre
         f'<path d="M0 0 L{W * 0.55} 0 L0 {H * 0.42} Z" fill="#fff" fill-opacity="0.18"/>',
         # bloc photo
         '<rect x="34" y="34" width="190" height="190" rx="54" fill="#D9DAE0" stroke="#C2C3C9" stroke-width="3"/>']
    for (cx, cy) in [(88, 88), (88, 170), (170, 129)]:
        o.append(f'<circle cx="{cx}" cy="{cy}" r="36" fill="#BFC0C6"/><circle cx="{cx}" cy="{cy}" r="29" fill="url(#lens)"/>'
                 f'<circle cx="{cx - 8}" cy="{cy - 9}" r="5" fill="#fff" fill-opacity="0.35"/>')
    o.append('<circle cx="182" cy="74" r="11" fill="#F5F0E6" stroke="#C2C3C9" stroke-width="2"/>')  # flash
    # petit logo : bloc d'herbe stylisé
    o.append(f'<g transform="translate({W / 2 - 34},{H / 2 - 34})"><rect width="68" height="68" rx="14" fill="#8A6A48"/>'
             f'<rect width="68" height="24" rx="12" fill="#7DBE5C"/><rect y="12" width="68" height="12" fill="#7DBE5C"/></g>')
    return f'<svg xmlns="http://www.w3.org/2000/svg" width="{W}" height="{H}" viewBox="0 0 {W} {H}">{"".join(o)}</svg>'


def render(svg):
    png = cairosvg.svg2png(bytestring=svg.encode('utf-8'), output_width=W * S, output_height=H * S)
    return Image.open(io.BytesIO(png)).convert('RGBA').resize((W, H), Image.LANCZOS)


atlas = Image.new('RGBA', (1024, 1024), (0, 0, 0, 0))
atlas.paste(render(front_svg()), (0, 0))
atlas.paste(render(back_svg()), (512, 0))
atlas.paste(Image.new('RGBA', (32, 32), (199, 199, 204, 255)), (992, 0))  # tranche alu clair
os.makedirs(os.path.dirname(OUT), exist_ok=True)
atlas.save(OUT)
print('écrit', os.path.abspath(OUT))
