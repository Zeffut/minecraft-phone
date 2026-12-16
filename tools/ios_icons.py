"""Icônes d'apps, style iOS : fonds en dégradé façon iPhone, pictogrammes pleins (pas en trait),
quelques icônes illustrées (Réglages, Météo, Plans, Boussole, Photos, Notes, Calculette, Appareil, Banque).
Dessin dans un carré de 100 ; rendu en 192 px par tools/gen_ui_assets.py.
Thème sombre (façon iOS 18) : fond graphite, les parties blanches du pictogramme prennent la teinte de l'app.
Jeton INK = encre blanche en clair / teinte de l'app en sombre.
"""
import io, math
import cairosvg
from PIL import Image


def squircle(size, n=5.0, steps=200):
    h = size / 2
    pts = []
    for i in range(steps):
        t = 2 * math.pi * i / steps
        c, s_ = math.cos(t), math.sin(t)
        pts.append(f'{h + h * math.copysign(abs(c) ** (2 / n), c):.2f} {h + h * math.copysign(abs(s_) ** (2 / n), s_):.2f}')
    return 'M' + ' L'.join(pts) + 'Z'


def gear(cx, cy, r_out, r_in, teeth, hole=0.0, round_=0.18):
    pts = []
    n = teeth * 4
    for i in range(n):
        a = 2 * math.pi * i / n - math.pi / 2
        r = r_out if (i % 4) in (1, 2) else r_in
        pts.append((cx + r * math.cos(a), cy + r * math.sin(a)))
    d = 'M' + ' L'.join(f'{x:.2f} {y:.2f}' for x, y in pts) + 'Z'
    if hole:
        d += f'M{cx + hole} {cy}a{hole} {hole} 0 1 0 {-2 * hole} 0a{hole} {hole} 0 1 0 {2 * hole} 0z'
    return d


def ticks(cx, cy, r1, r2, n, w, color, long_every=0, r1_long=None, w_long=None, op=1.0):
    out = ''
    for i in range(n):
        a = 2 * math.pi * i / n
        lo = long_every and i % long_every == 0
        ra = (r1_long if lo and r1_long else r1)
        x1, y1 = cx + ra * math.sin(a), cy - ra * math.cos(a)
        x2, y2 = cx + r2 * math.sin(a), cy - r2 * math.cos(a)
        out += (f'<line x1="{x1:.2f}" y1="{y1:.2f}" x2="{x2:.2f}" y2="{y2:.2f}" stroke="{color}" '
                f'stroke-width="{(w_long if lo and w_long else w)}" stroke-linecap="round" opacity="{op}"/>')
    return out


HANDSET = ('M6.62 10.79c1.44 2.83 3.76 5.14 6.59 6.59l2.2-2.2c.27-.27.67-.36 1.02-.24 1.12.37 2.33.57 3.57.57.55 0 1 .45 1 1V20'
           'c0 .55-.45 1-1 1-9.39 0-17-7.61-17-17 0-.55.45-1 1-1h3.5c.55 0 1 .45 1 1 0 1.25.2 2.45.57 3.57.11.35.03.74-.25 1.02l-2.2 2.2z')

GREEN = ('#6CF587', '#1DC23E')

# app : (fond haut, fond bas, teinte en sombre, dessin)
ICONS = {}

ICONS['phone'] = (*GREEN, None,
    f'<g transform="translate(19 19) scale(2.58)"><path d="{HANDSET}" fill="INK"/></g>')

ICONS['messages'] = (*GREEN, None,
    '<ellipse cx="50" cy="47" rx="31.5" ry="26.5" fill="INK"/>'
    '<path d="M28 60 C27.5 69 23 74.5 17.5 77.5 C28 78.5 36 75 41 70 Z" fill="INK"/>')

ICONS['facetime'] = (*GREEN, None,
    '<rect x="15" y="31" width="47" height="38" rx="10" fill="INK"/>'
    '<path d="M65 45.5 L81 34.5 Q85.5 31.8 85.5 37 V63 Q85.5 68.2 81 65.5 L65 54.5 Z" fill="INK"/>')

ICONS['contacts'] = ('#F4F4F7', '#D4D4DA', '#B0B0B8',
    '<defs><linearGradient id="ct" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#A9A9B0"/><stop offset="1" stop-color="#7C7C84"/></linearGradient></defs>'
    '<circle cx="50" cy="40" r="16" fill="url(#ct)"/>'
    '<path d="M19 86 C19 66 33 59 50 59 C67 59 81 66 81 86 Z" fill="url(#ct)"/>'
    '<rect x="88" y="16" width="12" height="16" rx="3" fill="#FF9F0A"/><rect x="88" y="35" width="12" height="16" rx="3" fill="#34C759"/>'
    '<rect x="88" y="54" width="12" height="16" rx="3" fill="#0A84FF"/>')

ICONS['camera'] = ('#ECECF0', '#B4B4BC', '#D1D1D6',
    '<defs><radialGradient id="lens" cx="0.4" cy="0.35" r="0.7"><stop offset="0" stop-color="#4D6489"/><stop offset="0.55" stop-color="#162036"/><stop offset="1" stop-color="#05070D"/></radialGradient>'
    '<linearGradient id="body" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#48484C"/><stop offset="1" stop-color="#1F1F22"/></linearGradient></defs>'
    '<path d="M38 27 L42 21 H58 L62 27 Z" fill="url(#body)"/>'
    '<rect x="12" y="26" width="76" height="52" rx="11" fill="url(#body)"/>'
    '<rect x="12" y="38" width="76" height="28" fill="#000" opacity="0.18"/>'
    '<circle cx="50" cy="52" r="19.5" fill="#8E8E93"/><circle cx="50" cy="52" r="16.5" fill="#111"/>'
    '<circle cx="50" cy="52" r="13" fill="url(#lens)"/><circle cx="45" cy="47" r="3.6" fill="#fff" opacity="0.55"/>'
    '<circle cx="78" cy="35" r="3.6" fill="#FFD60A"/>')

def _petals():
    cols = ['#FF9F0A', '#FFD60A', '#30D158', '#40C8E0', '#0A84FF', '#BF5AF2', '#FF375F', '#FF453A']
    out = ''
    for i, c in enumerate(cols):
        out += (f'<g transform="rotate({i * 45} 50 50)"><rect x="41.5" y="14" width="17" height="36" rx="8.5" '
                f'fill="{c}" opacity="0.88" style="mix-blend-mode:multiply"/></g>')
    return out
ICONS['gallery'] = ('#FFFFFF', '#F1F1F4', '#FF9F0A', _petals())

ICONS['music'] = ('#FF6F86', '#F8263F', None,
    '<path d="M36 33 L74 24.5 V31 L36 39.5 Z" fill="INK"/>'
    '<rect x="36" y="33" width="5.5" height="38" fill="INK"/><rect x="68.5" y="24.5" width="5.5" height="38" fill="INK"/>'
    '<ellipse cx="31.5" cy="71" rx="10" ry="7.8" transform="rotate(-18 31.5 71)" fill="INK"/>'
    '<ellipse cx="64" cy="62.5" rx="10" ry="7.8" transform="rotate(-18 64 62.5)" fill="INK"/>')

ICONS['youtube'] = ('#FF4D45', '#D50F0F', None,
    '<path d="M39 30 L71 50 L39 70 Z" fill="INK" stroke="INK" stroke-width="8" stroke-linejoin="round"/>')

ICONS['bank'] = ('#2C2C2E', '#0B0B0C', None,
    '<rect x="15" y="20" width="70" height="44" rx="7" fill="#0A84FF"/>'
    '<rect x="15" y="29" width="70" height="44" rx="7" fill="#30D158"/>'
    '<rect x="15" y="38" width="70" height="44" rx="7" fill="#FF9F0A"/>'
    '<rect x="15" y="47" width="70" height="38" rx="7" fill="#FF453A"/>'
    '<path d="M15 60 H38 Q42 60 44 64 Q50 72 56 64 Q58 60 62 60 H85 V80 Q85 85 80 85 H20 Q15 85 15 80 Z" fill="#E5E5EA"/>')

ICONS['gps'] = ('#F5F1E6', '#E9E3D2', '#FF453A',
    '<path d="M0 62 Q22 54 40 70 T100 74 V100 H0 Z" fill="#8FD0F7"/>'
    '<path d="M58 0 H100 V38 Q80 44 66 30 Q58 20 58 0 Z" fill="#B6E39A"/>'
    '<path d="M-5 30 L105 52" stroke="#fff" stroke-width="9"/>'
    '<path d="M30 -5 L44 105" stroke="#FFD15C" stroke-width="10"/><path d="M30 -5 L44 105" stroke="#F2B230" stroke-width="10" fill="none" opacity="0"/>'
    '<path d="M72 -5 L60 105" stroke="#fff" stroke-width="6"/>'
    '<g transform="translate(50 50)"><path d="M0 18 C-6 9 -14 3 -14 -6 A14 14 0 0 1 14 -6 C14 3 6 9 0 18 Z" fill="#FF3B30" stroke="#fff" stroke-width="2.5"/>'
    '<circle cx="0" cy="-6" r="5" fill="#fff"/></g>')

ICONS['weather'] = ('#4AB2FF', '#1F6FE5', None,
    '<defs><radialGradient id="sun" cx="0.4" cy="0.4" r="0.6"><stop offset="0" stop-color="#FFE45C"/><stop offset="1" stop-color="#FFC300"/></radialGradient></defs>'
    '<circle cx="38" cy="37" r="17" fill="url(#sun)"/>'
    '<g fill="INK"><circle cx="54" cy="56" r="17"/><circle cx="72" cy="62" r="12"/><circle cx="35" cy="64" r="11"/>'
    '<rect x="35" y="58" width="37" height="17" rx="0"/><rect x="24" y="64" width="60" height="11" rx="5.5"/></g>')

ICONS['browser'] = ('#FFFFFF', '#EEEEF2', '#0A84FF',
    '<defs><linearGradient id="dial" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#1ED3FF"/><stop offset="1" stop-color="#1A5CF0"/></linearGradient></defs>'
    '<circle cx="50" cy="50" r="38" fill="url(#dial)"/>'
    + ticks(50, 50, 31, 35, 72, 1.1, '#fff', long_every=9, r1_long=28, w_long=1.8, op=0.9) +
    '<path d="M50 50 L74 26 L56 56 Z" fill="#FF3B30"/><path d="M50 50 L26 74 L44 44 Z" fill="#fff"/>'
    '<path d="M44 44 L74 26 L56 56 L26 74 Z" fill="none"/>')

ICONS['notes'] = ('#FFFFFF', '#F3F3F5', '#FFCC00',
    '<defs><linearGradient id="pad" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#FFE57A"/><stop offset="1" stop-color="#FFC800"/></linearGradient></defs>'
    '<rect x="0" y="0" width="100" height="29" fill="url(#pad)"/>'
    '<line x1="0" y1="31" x2="100" y2="31" stroke="#C7C7CC" stroke-width="1.6" stroke-dasharray="2.2 2.2"/>'
    '<g stroke="#D1D1D6" stroke-width="1.8"><line x1="12" y1="47" x2="100" y2="47"/><line x1="12" y1="61" x2="100" y2="61"/>'
    '<line x1="12" y1="75" x2="100" y2="75"/><line x1="12" y1="89" x2="100" y2="89"/></g>')

ICONS['calculator'] = ('#3A3A3C', '#111113', None,
    '<circle cx="31" cy="31" r="15" fill="#6E6E73"/><circle cx="69" cy="31" r="15" fill="#6E6E73"/>'
    '<circle cx="31" cy="69" r="15" fill="#6E6E73"/><circle cx="69" cy="69" r="15" fill="#FF9F0A"/>'
    '<g stroke="#fff" stroke-width="3.6" stroke-linecap="round">'
    '<line x1="24" y1="31" x2="38" y2="31"/><line x1="31" y1="24" x2="31" y2="38"/>'
    '<line x1="62" y1="31" x2="76" y2="31"/>'
    '<line x1="26" y1="64" x2="36" y2="74"/><line x1="36" y1="64" x2="26" y2="74"/>'
    '<line x1="62" y1="65" x2="76" y2="65"/><line x1="62" y1="73" x2="76" y2="73"/></g>')

def _memo():
    hs = [10, 22, 36, 50, 30, 42, 24, 14, 8]
    out = '<defs><linearGradient id="wav" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#FF7A6E"/><stop offset="1" stop-color="#FF2D20"/></linearGradient></defs>'
    x0 = 50 - (len(hs) - 1) * 7.5 / 2
    for i, h in enumerate(hs):
        out += f'<rect x="{x0 + i * 7.5 - 2.4:.2f}" y="{50 - h / 2}" width="4.8" height="{h}" rx="2.4" fill="url(#wav)"/>'
    return out
ICONS['voicememos'] = ('#2E2E31', '#0A0A0B', None, _memo())

ICONS['compass'] = ('#2E2E31', '#0A0A0B', None,
    '<circle cx="50" cy="50" r="38" fill="#1C1C1E" stroke="#3A3A3C" stroke-width="1.2"/>'
    + ticks(50, 50, 31.5, 35.5, 60, 1.0, '#fff', long_every=5, r1_long=29.5, w_long=1.8, op=0.95) +
    '<path d="M50 20 L56 50 H44 Z" fill="#FF3B30"/><path d="M50 80 L56 50 H44 Z" fill="#F2F2F7"/>'
    '<circle cx="50" cy="50" r="3.2" fill="#1C1C1E" stroke="#8E8E93" stroke-width="1.2"/>')

ICONS['settings'] = ('#D4D4D9', '#94949B', '#AEAEB2',
    '<defs><linearGradient id="gr" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#4A4A4F"/><stop offset="1" stop-color="#232326"/></linearGradient></defs>'
    f'<path d="{gear(50, 50, 39, 34.5, 26)}" fill="url(#gr)"/>'
    '<circle cx="50" cy="50" r="29" fill="#C9C9CE"/><circle cx="50" cy="50" r="26.5" fill="url(#gr)"/>'
    + ''.join(f'<rect x="48.2" y="26" width="3.6" height="48" rx="1.8" fill="#C9C9CE" transform="rotate({a} 50 50)"/>' for a in (0, 60, 120)) +
    f'<path d="{gear(50, 50, 15, 12, 12)}" fill="url(#gr)" stroke="#C9C9CE" stroke-width="1.6"/>'
    '<circle cx="50" cy="50" r="5.5" fill="#C9C9CE"/>')

ICONS['chatgpt'] = ('#2E2E31', '#0A0A0B', '#FFFFFF',
    '<path d="M44 18 C46 37 51 43 70 46 C51 49 46 55 44 74 C42 55 37 49 18 46 C37 43 42 37 44 18 Z" fill="INK"/>'
    '<path d="M72 20 C73 28 75 30 83 31 C75 32 73 34 72 42 C71 34 69 32 61 31 C69 30 71 28 72 20 Z" fill="INK" opacity="0.9"/>'
    '<path d="M70 62 C70.7 67 72 68.3 77 69 C72 69.7 70.7 71 70 76 C69.3 71 68 69.7 63 69 C68 68.3 69.3 67 70 62 Z" fill="INK" opacity="0.75"/>')

DARK_BG = ('#3A3A3C', '#161618')
# En sombre, ces icônes illustrées gardent leurs couleurs, seul le fond passe en graphite (comme sur iPhone).
DARK_KEEP_BG = {'settings', 'bank', 'calculator', 'voicememos', 'compass', 'chatgpt'}


def svg(app, dark=False, size=192):
    top, bot, tint, body = ICONS[app]
    shape = squircle(100)
    if dark:
        t, b = (top, bot) if app in DARK_KEEP_BG else DARK_BG
        if app in ('notes',):
            body = body.replace('stroke="#D1D1D6"', 'stroke="#48484A"').replace('stroke="#C7C7CC"', 'stroke="#636366"')
        if app == 'gps':
            body = body.replace('#8FD0F7', '#2D5D80').replace('#B6E39A', '#3D6B3A').replace('stroke="#fff"', 'stroke="#6B6B70"').replace('#FFD15C', '#B08A2E')
        if app == 'contacts':
            body = body.replace('#A9A9B0', '#C7C7CC').replace('#7C7C84', '#8E8E93')
        tint_t, tint_b = (tint, tint) if tint else (top, bot)
        ink = 'url(#ink)'
    else:
        t, b = top, bot
        tint_t = tint_b = '#fff'
        ink = '#fff'
    body = body.replace('"INK"', f'"{ink}"')
    return (f'<svg xmlns="http://www.w3.org/2000/svg" width="{size}" height="{size}" viewBox="0 0 100 100"><defs>'
            f'<linearGradient id="bg" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="{t}"/><stop offset="1" stop-color="{b}"/></linearGradient>'
            f'<linearGradient id="ink" gradientUnits="userSpaceOnUse" x1="0" y1="18" x2="0" y2="82"><stop offset="0" stop-color="{tint_t}"/><stop offset="1" stop-color="{tint_b}"/></linearGradient>'
            '<linearGradient id="gl" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#fff" stop-opacity="0.16"/><stop offset="0.5" stop-color="#fff" stop-opacity="0"/></linearGradient>'
            f'<clipPath id="c"><path d="{shape}"/></clipPath></defs>'
            f'<g clip-path="url(#c)"><rect width="100" height="100" fill="url(#bg)"/>{body}<rect width="100" height="100" fill="url(#gl)"/></g>'
            f'<path d="{shape}" fill="none" stroke="#fff" stroke-opacity="{0.10 if dark else 0.22}" stroke-width="1.2"/></svg>')


def icon(app, dark=False, size=192, ss=3):
    data = cairosvg.svg2png(bytestring=svg(app, dark, size).encode(), output_width=size * ss, output_height=size * ss)
    return Image.open(io.BytesIO(data)).convert('RGBA').resize((size, size), Image.LANCZOS)
