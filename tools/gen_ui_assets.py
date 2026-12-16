"""Génère les images de l'interface du téléphone (DA « Verre ») :
  - icônes d'apps (style iOS, dessinées dans ios_icons.py) : assets/mcphone/textures/phone/ui/icons/<id>.png et icons/dark/<id>.png (192 x 192)
  - pictogrammes blancs: assets/mcphone/textures/phone/ui/glyphs/<id>.png   (64 x 64, blanc sur transparent)
  - fonds d'écran      : assets/mcphone/textures/phone/ui/wallpapers/<n>.png (560 x 1194)
Usage : pip install cairosvg pillow && python3 tools/gen_ui_assets.py
"""
import io, os
import cairosvg
from PIL import Image

ROOT = os.path.join(os.path.dirname(__file__), "..", "common/src/main/resources/assets/mcphone/textures/phone/ui")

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
    'calc': 'M6 3h12v18H6zM8.5 6h7v3h-7zM9 13h0M12 13h0M15 13h0M9 17h0M12 17h0M15 17h0',
    'web': 'M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18zM15.5 8.5l-2 5-5 2 2-5z',
    'yt': 'M8 5.5v13l11-6.5z',
    'gpt': 'M12 3c.7 4.6 3.4 7.3 8 8-4.6.7-7.3 3.4-8 8-.7-4.6-3.4-7.3-8-8 4.6-.7 7.3-3.4 8-8z',
    'sun': 'M12 16a4 4 0 1 0 0-8 4 4 0 0 0 0 8zM12 2v2M12 20v2M2 12h2M20 12h2M5 5l1.5 1.5M17.5 17.5 19 19M5 19l1.5-1.5M17.5 6.5 19 5',
}

# Icônes d'apps unifiées (DA « Verre », façon iOS) : même grille 24 (glyphe dans 60 % de l'icône), même forme
# (super-ellipse aux coins continus), même dégradé vertical (clair en haut), même trait (1,9 / 24), rendu en 192 px.
# (glyphe, rempli ?, haut du dégradé, bas du dégradé, couleur du glyphe)
APPS = {
    'phone': ('tel', True, '#5BF675', '#0CBD2A', '#fff'),
    'messages': ('msg', True, '#5BF675', '#0CBD2A', '#fff'),
    'facetime': ('ft', True, '#5BF675', '#0CBD2A', '#fff'),
    'camera': ('cam', False, '#E5E5EA', '#A1A1A8', '#1C1C1E'),
    'music': ('mus', True, '#FF6B7A', '#FA233B', '#fff'),
    'contacts': ('ct', False, '#D1D1D6', '#8E8E93', '#fff'),
    'gallery': ('gal', False, '#FFC24D', '#FF8A00', '#fff'),
    'bank': ('bank', False, '#8E8CFF', '#4B48E0', '#fff'),
    'gps': ('gps', False, '#5AC8FF', '#0A72E8', '#fff'),
    'notes': ('note', False, '#FFE680', '#FFC800', '#3A3A3C'),
    'settings': ('gear', False, '#AEAEB2', '#636366', '#fff'),
    'calculator': ('calc', False, '#3A3A3C', '#1C1C1E', '#FF9F0A'),
    'weather': ('wea', True, '#4FB3FF', '#1C6FE8', '#fff'),
    'browser': ('web', False, '#5AC8FF', '#0A6CFF', '#fff'),
    'youtube': ('yt', True, '#FF5A4F', '#E00F0F', '#fff'),
    'chatgpt': ('gpt', True, '#3A3A3C', '#0B0B0C', '#fff'),
    'voicememos': ('memo', False, '#3A3A3C', '#1C1C1E', '#FF453A'),
    'compass': ('cmp', False, '#3A3A3C', '#1C1C1E', '#fff'),
}


def gear_path(cx=12, cy=12, r_out=9.2, r_in=7.0, teeth=8, hole=3.0):
    """Roue dentée (réglages) : dents arrondies, trou central."""
    import math
    pts = []
    n = teeth * 4
    for i in range(n):
        a = 2 * math.pi * i / n - math.pi / 2
        r = r_out if (i % 4) in (1, 2) else r_in
        pts.append((cx + r * math.cos(a), cy + r * math.sin(a)))
    d = 'M' + ' L'.join(f'{x:.2f} {y:.2f}' for x, y in pts) + 'Z'
    return d + f'M{cx + hole} {cy}a{hole} {hole} 0 1 0 {-2 * hole} 0a{hole} {hole} 0 1 0 {2 * hole} 0z'


P['gear'] = gear_path()
P['wea'] = 'M9.5 9.5a3.2 3.2 0 1 1 5.6 2.6M9 4.2v1.3M4.4 8.6h1.3M5.8 5l.9.9M13.2 5l-.9.9M7.5 19.5a3.3 3.3 0 0 1 .3-6.6 4.6 4.6 0 0 1 8.8 1.2 2.7 2.7 0 0 1-.2 5.4z'
P['ct'] = 'M12 12.2a3.6 3.6 0 1 0 0-7.2 3.6 3.6 0 0 0 0 7.2zM5.5 19.8a6.5 6.5 0 0 1 13 0'
P['calc'] = 'M7 3.5h10a1.5 1.5 0 0 1 1.5 1.5v14a1.5 1.5 0 0 1-1.5 1.5H7A1.5 1.5 0 0 1 5.5 19V5A1.5 1.5 0 0 1 7 3.5zM8.5 6.5h7v3h-7zM9 13h.01M12 13h.01M15 13h.01M9 16.5h.01M12 16.5h.01M15 16.5h.01'
P['note'] = 'M7 3.5h10a1.5 1.5 0 0 1 1.5 1.5v14a1.5 1.5 0 0 1-1.5 1.5H7A1.5 1.5 0 0 1 5.5 19V5A1.5 1.5 0 0 1 7 3.5zM9 8.5h6M9 12h6M9 15.5h4'
P['cam'] = 'M3.5 8.5a1.5 1.5 0 0 1 1.5-1.5h2.5l1.8-2.5h5.4L16.5 7H19a1.5 1.5 0 0 1 1.5 1.5v9A1.5 1.5 0 0 1 19 19H5a1.5 1.5 0 0 1-1.5-1.5zM12 16.3a3.6 3.6 0 1 0 0-7.2 3.6 3.6 0 0 0 0 7.2z'
P['gal'] = 'M4.5 5h15a1 1 0 0 1 1 1v12a1 1 0 0 1-1 1h-15a1 1 0 0 1-1-1V6a1 1 0 0 1 1-1zM3.5 15.5l4.5-4.5 4 4 2.5-2.5 6 6M15.5 9.6a1.4 1.4 0 1 0 0-.01'
P['msg'] = 'M12 4.5c4.7 0 8.5 3 8.5 6.8S16.7 18 12 18c-.9 0-1.8-.1-2.6-.3L5 19.6l1.2-3.4C4.5 14.9 3.5 13.2 3.5 11.3 3.5 7.5 7.3 4.5 12 4.5z'
P['ft'] = 'M3.5 8a1.5 1.5 0 0 1 1.5-1.5h8.5A1.5 1.5 0 0 1 15 8v8a1.5 1.5 0 0 1-1.5 1.5H5A1.5 1.5 0 0 1 3.5 16zM16 10.3l4.5-2.6v8.6L16 13.7z'
P['mus'] = 'M9.5 17.5V6.2l9-1.7v11M9.5 17.5a2.5 2.5 0 1 1-5 0 2.5 2.5 0 0 1 5 0zM18.5 15.5a2.5 2.5 0 1 1-5 0 2.5 2.5 0 0 1 5 0z'
P['memo'] = 'M4 10.5v3M7 8v8M10 5v14M13 8.5v7M16 6.5v11M19 10v4'
P['cmp'] = 'M12 20.5a8.5 8.5 0 1 0 0-17 8.5 8.5 0 0 0 0 17zM12 3.5v1.6M12 18.9v1.6M3.5 12h1.6M18.9 12h1.6'
# Formes pleines ajoutées par-dessus le glyphe, avec leur propre couleur : aiguille rouge (nord) et blanche (sud).
EXTRA = {'compass': [('M12 6.2l2.5 5.8h-5z', '#FF453A'), ('M12 17.8l2.5-5.8h-5z', '#F2F2F7')]}
P['bank'] = 'M3.5 9.5L12 4.5l8.5 5zM5.5 11.5v6M9.8 11.5v6M14.2 11.5v6M18.5 11.5v6M3.5 20h17'

# Pictogrammes de l'interface (viewBox 24, trait).
G = {
    'back': 'M15 4l-8 8 8 8',
    'forward': 'M9 4l8 8-8 8',
    'starline': 'M12 3l2.7 5.6 6.1.9-4.4 4.3 1 6.1L12 17l-5.4 2.9 1-6.1L3.2 9.5l6.1-.9z',
    'reload': 'M20 12a8 8 0 1 1-2.3-5.7M20 4v5h-5',
    'book': 'M4 5a2 2 0 0 1 2-2h5v17H6a2 2 0 0 0-2 2zM20 5a2 2 0 0 0-2-2h-5v17h5a2 2 0 0 1 2 2z',
    'chevron': 'M9 5l7 7-7 7',
    'plus': 'M12 5v14M5 12h14',
    'send': 'M12 19V5M6 11l6-6 6 6',
    'trash': 'M4 7h16M9 7V4h6v3M6 7l1 13h10l1-13',
    'play': 'M7 4l13 8-13 8z',
    'pause': 'M7 4v16M17 4v16',
    'next': 'M5 5l10 7-10 7zM19 5v14',
    'prev': 'M19 5L9 12l10 7zM5 5v14',
    'search': 'M11 18a7 7 0 1 0 0-14 7 7 0 0 0 0 14zM16 16l5 5',
    'pin': 'M12 21s-7-6.5-7-12a7 7 0 0 1 14 0c0 5.5-7 12-7 12zM12 11.5a2.5 2.5 0 1 0 0-5 2.5 2.5 0 0 0 0 5z',
    'check': 'M5 12.5l4.5 4.5L19 7',
    'close': 'M6 6l12 12M18 6L6 18',
    'hangup': 'M3 14c5-5 13-5 18 0l-2.5 2.5-3.5-2v-2.5a12 12 0 0 0-6 0v2.5l-3.5 2z',
    'call': 'M6 3h3l2 5-2 1a11 11 0 0 0 6 6l1-2 5 2v3a2 2 0 0 1-2 2A17 17 0 0 1 4 5a2 2 0 0 1 2-2z',
    'mic': 'M12 15a3 3 0 0 0 3-3V6a3 3 0 0 0-6 0v6a3 3 0 0 0 3 3zM6 11a6 6 0 0 0 12 0M12 17v4',
    'micoff': 'M12 15a3 3 0 0 0 3-3V6a3 3 0 0 0-6 0v6a3 3 0 0 0 3 3zM6 11a6 6 0 0 0 12 0M12 17v4M4 4l16 16',
    'video': 'M3 7h12v10H3zM15 11l6-3v8l-6-3',
    'speaker': 'M4 9h4l5-4v14l-5-4H4zM16 9a4 4 0 0 1 0 6M18.5 6.5a8 8 0 0 1 0 11',
    'heart': 'M12 20s-8-5-8-11a4.5 4.5 0 0 1 8-3 4.5 4.5 0 0 1 8 3c0 6-8 11-8 11z',
    'image': 'M3 4h18v16H3zM3 16l5-5 4 4 3-3 6 6',
    'star': 'M12 3l2.7 5.6 6.1.9-4.4 4.3 1 6.1L12 17l-5.4 2.9 1-6.1L3.2 9.5l6.1-.9z',
    'compass': 'M12 3l4 9-4 9-4-9z',
    'arrow': 'M12 3l6 17-6-4-6 4z',
    'wallpaper': 'M4 4h16v16H4zM4 15l4-4 3 3 4-5 5 6',
    'clock': 'M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18zM12 7v5l3 2',
    'info': 'M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18zM12 11v6M12 7.5v.5',
    'bell': 'M6 16V11a6 6 0 0 1 12 0v5l2 2H4zM10 20a2 2 0 0 0 4 0',
    'user': 'M12 12a4 4 0 1 0 0-8 4 4 0 0 0 0 8zM4 21a8 8 0 0 1 16 0',
    'lock': 'M6 11h12v10H6zM8.5 11V7.5a3.5 3.5 0 0 1 7 0V11M12 15v2',
    'phone': 'M8 2h8a2 2 0 0 1 2 2v16a2 2 0 0 1-2 2H8a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2zM11 18.5h2',
    'block': 'M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18zM5.6 5.6l12.8 12.8',
    'shuffle': 'M4 7h4l8 10h4M4 17h4l8-10h4M18 5l2 2-2 2M18 15l2 2-2 2',
    'repeat': 'M5 10V8a2 2 0 0 1 2-2h12M16 3l3 3-3 3M19 14v2a2 2 0 0 1-2 2H5M8 21l-3-3 3-3',
    'flip': 'M4 12a8 8 0 0 1 14-5M20 12a8 8 0 0 1-14 5M18 3v4h-4M6 21v-4h4',
    'moon': 'M20 14.5A8 8 0 0 1 9.5 4 8 8 0 1 0 20 14.5z',
    'rain': 'M7 15a4 4 0 0 1 .5-8 5.5 5.5 0 0 1 10.5 1.5A3.5 3.5 0 0 1 17 15zM8 18l-1 2M12 18l-1 2M16 18l-1 2',
    'storm': 'M7 14a4 4 0 0 1 .5-8 5.5 5.5 0 0 1 10.5 1.5A3.5 3.5 0 0 1 17 14zM13 14l-3 4h4l-3 4',
    'cloud': 'M7 18a4 4 0 0 1 .5-8 5.5 5.5 0 0 1 10.5 1.5A3.5 3.5 0 0 1 17 18z',
    'money': 'M3 7h18v10H3zM12 15a3 3 0 1 0 0-6 3 3 0 0 0 0 6zM6 10v4M18 10v4',
    'comment': 'M4 5h16v11H9l-5 4z',
    'edit': 'M4 20h4L19 9l-4-4L4 16zM13 7l4 4',
    'globe': 'M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18zM3 12h18M12 3c3 3.5 3 14.5 0 18M12 3c-3 3.5-3 14.5 0 18',
    'sun': 'M12 16a4 4 0 1 0 0-8 4 4 0 0 0 0 8zM12 2v2M12 20v2M2 12h2M20 12h2M5 5l1.5 1.5M17.5 17.5 19 19M5 19l1.5-1.5M17.5 6.5 19 5',
    'wifi': 'M2 9a15 15 0 0 1 20 0M5.5 12.5a10 10 0 0 1 13 0M9 16a5 5 0 0 1 6 0M12 19.5v.5',
    'grid': 'M4 4h6v6H4zM14 4h6v6h-6zM4 14h6v6H4zM14 14h6v6h-6z',
    'thumbup': 'M7 11v9H4v-9zM7 11l4-8a2 2 0 0 1 3 2l-1 5h6a2 2 0 0 1 2 2.3l-1.3 6A2 2 0 0 1 17.7 20H7',
    'thumbdown': 'M7 13V4H4v9zM7 13l4 8a2 2 0 0 0 3-2l-1-5h6a2 2 0 0 0 2-2.3l-1.3-6A2 2 0 0 0 17.7 4H7',
    'camera': 'M4 8h3l2-3h6l2 3h3v11H4zM12 16.5a3.5 3.5 0 1 0 0-7 3.5 3.5 0 0 0 0 7z',
    'share': 'M12 3v12M8 7l4-4 4 4M6 11H5v10h14V11h-1',
    'heartline': 'M12 20s-8-5-8-11a4.5 4.5 0 0 1 8-3 4.5 4.5 0 0 1 8 3c0 6-8 11-8 11z',
    'bolt': 'M13 2L5 14h6l-1 8 8-12h-6z',
    'people': 'M9 11a3.5 3.5 0 1 0 0-7 3.5 3.5 0 0 0 0 7zM2 20a7 7 0 0 1 14 0M16 4.5a3.5 3.5 0 0 1 0 6.5M18 14a7 7 0 0 1 4 6',
    'copy': 'M8 8h12v12H8zM16 8V4H4v12h4',
    'reply': 'M10 8L4 13l6 5M4 13h11a5 5 0 0 1 5 5v1',
    'photos': 'M12 12m-3 0a3 3 0 1 0 6 0 3 3 0 1 0-6 0M12 3v4M12 17v4M3 12h4M17 12h4M5.6 5.6l2.9 2.9M15.5 15.5l2.9 2.9M5.6 18.4l2.9-2.9M15.5 8.5l2.9-2.9',
    'chevdown': 'M5 9l7 7 7-7',
    'folder': 'M3 6a1 1 0 0 1 1-1h5l2 2h9a1 1 0 0 1 1 1v10a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1zM3 10h18',
    'laptop': 'M5 5h14v10H5zM2 19h20M9 19l1-2h4l1 2',
    'music': 'M9 18V5l11-2v13M9 18a3 3 0 1 1-6 0 3 3 0 0 1 6 0zM20 16a3 3 0 1 1-6 0 3 3 0 0 1 6 0z',
    'fire': 'M12 21a7 7 0 0 0 7-7c0-5-4-6-5-11-2 2-3 4-3 6-1-1-2-2-2-4-2 2-4 5-4 9a7 7 0 0 0 7 7zM12 21a3 3 0 0 1-3-3c0-2 2-3 3-5 1 2 3 3 3 5a3 3 0 0 1-3 3z',
}


def squircle(size, n=5.0, steps=160):
    """Contour d'icône iOS (super-ellipse |x|^n + |y|^n = 1) : coins continus, plus doux qu'un rectangle arrondi."""
    import math
    h = size / 2
    pts = []
    for i in range(steps):
        t = 2 * math.pi * i / steps
        c, s_ = math.cos(t), math.sin(t)
        x = h + h * math.copysign(abs(c) ** (2 / n), c)
        y = h + h * math.copysign(abs(s_) ** (2 / n), s_)
        pts.append(f'{x:.2f} {y:.2f}')
    return 'M' + ' L'.join(pts) + 'Z'


def svg_icon(d, filled, top, bottom, fg, size=192, dark=False, extra=None):
    """Icône d'app. Sombre (façon iOS 18) : fond presque noir, glyphe aux couleurs de l'app."""
    shape = squircle(size)
    s = size * 0.6 / 24
    off = size * 0.2
    sw = 1.9
    if dark:
        bg = ('<linearGradient id="bg" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#3A3A3C"/>'
              '<stop offset="1" stop-color="#161618"/></linearGradient>'
              f'<linearGradient id="fg" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="{top}"/><stop offset="1" stop-color="{bottom}"/></linearGradient>')
        ink = 'url(#fg)' if top.lower() not in ('#3a3a3c', '#e5e5ea', '#d1d1d6', '#aeaeb2') else (fg if fg in ('#FF9F0A', '#FF453A') else '#E5E5EA')
    else:
        bg = (f'<linearGradient id="bg" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="{top}"/>'
              f'<stop offset="1" stop-color="{bottom}"/></linearGradient>')
        ink = fg
    gloss = ('<linearGradient id="gl" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#fff" stop-opacity="0.28"/>'
             '<stop offset="0.5" stop-color="#fff" stop-opacity="0.04"/><stop offset="1" stop-color="#000" stop-opacity="0.06"/></linearGradient>')
    fill = ink if filled else 'none'
    extra = ''.join(f'<path d="{ed}" fill="{ec}" stroke="{ec}" stroke-width="0.6" stroke-linejoin="round"/>' for ed, ec in (extra or []))
    glyph = (f'<g transform="translate({off},{off}) scale({s})"><path d="{d}" fill="{fill}" fill-rule="evenodd" stroke="{ink}" '
             f'stroke-width="{sw}" stroke-linecap="round" stroke-linejoin="round"/>{extra}</g>')
    shadow = (f'<g transform="translate({off},{off + size * 0.012}) scale({s})" opacity="0.18"><path d="{d}" fill="{"#000" if filled else "none"}" '
              f'fill-rule="evenodd" stroke="#000" stroke-width="{sw}" stroke-linecap="round" stroke-linejoin="round"/></g>') if not dark else ''
    rim = f'<path d="{shape}" fill="none" stroke="#fff" stroke-opacity="{0.10 if dark else 0.18}" stroke-width="{size * 0.012}"/>'
    return (f'<svg xmlns="http://www.w3.org/2000/svg" width="{size}" height="{size}"><defs>{bg}{gloss}'
            f'<clipPath id="c"><path d="{shape}"/></clipPath></defs>'
            f'<g clip-path="url(#c)"><rect width="{size}" height="{size}" fill="url(#bg)"/>'
            f'<rect width="{size}" height="{size}" fill="url(#gl)"/>{shadow}{glyph}</g>{rim}</svg>')


def svg_glyph(d, size=64, filled=False):
    s = size / 24
    fill = '#fff' if filled else 'none'
    return (f'<svg xmlns="http://www.w3.org/2000/svg" width="{size}" height="{size}"><g transform="scale({s})">'
            f'<path d="{d}" fill="{fill}" stroke="#fff" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"/></g></svg>')


FILLED = {'play', 'next', 'prev', 'hangup', 'heart', 'star', 'arrow', 'compass', 'moon', 'thumbup', 'thumbdown', 'bolt'}

WW, WH = 560, 1194


def wall_plains():
    return (f'<rect width="280" height="597" fill="url(#sky)"/>'
            f'<defs><linearGradient id="sky" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#BFE0F7"/><stop offset="1" stop-color="#E4F2FB"/></linearGradient></defs>'
            '<rect x="222" y="347" width="30" height="30" fill="#FFE9A8"/>'
            '<rect x="40" y="120" width="60" height="14" fill="#fff" opacity="0.8"/><rect x="52" y="110" width="30" height="12" fill="#fff" opacity="0.8"/>'
            '<rect x="170" y="200" width="70" height="14" fill="#fff" opacity="0.7"/>'
            '<rect x="0" y="447" width="120" height="150" fill="#8CC96B"/><rect x="110" y="477" width="90" height="120" fill="#7DBE5C"/>'
            '<rect x="190" y="427" width="90" height="170" fill="#8CC96B"/><rect x="0" y="527" width="280" height="70" fill="#9A7652"/>')


def wall_night():
    stars = ''.join(f'<rect x="{(i * 73) % 270 + 5}" y="{(i * 151) % 380 + 10}" width="{2 + i % 2}" height="{2 + i % 2}" fill="#fff" opacity="{0.4 + (i % 5) / 10}"/>' for i in range(46))
    return ('<defs><linearGradient id="n" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#0B1026"/><stop offset="1" stop-color="#2B2F5A"/></linearGradient></defs>'
            '<rect width="280" height="597" fill="url(#n)"/>' + stars +
            '<rect x="190" y="90" width="40" height="40" fill="#F2F0E4"/><rect x="200" y="98" width="8" height="8" fill="#D8D5C4"/><rect x="214" y="114" width="10" height="8" fill="#D8D5C4"/>'
            '<rect x="0" y="470" width="90" height="127" fill="#1E3A2B"/><rect x="80" y="500" width="120" height="97" fill="#173023"/><rect x="190" y="455" width="90" height="142" fill="#1E3A2B"/>')


def wall_sunset():
    return ('<defs><linearGradient id="s" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#FF8A5B"/><stop offset="0.55" stop-color="#FFC27A"/><stop offset="1" stop-color="#FFE3B0"/></linearGradient></defs>'
            '<rect width="280" height="597" fill="url(#s)"/><rect x="100" y="330" width="80" height="80" fill="#FFF1C9" opacity="0.9"/>'
            '<rect x="0" y="430" width="280" height="167" fill="#E8C27E"/><rect x="0" y="480" width="280" height="117" fill="#D9AE66"/>'
            '<rect x="40" y="380" width="14" height="60" fill="#5E8C3A"/><rect x="28" y="398" width="12" height="8" fill="#5E8C3A"/><rect x="54" y="392" width="12" height="8" fill="#5E8C3A"/>'
            '<rect x="220" y="400" width="12" height="44" fill="#5E8C3A"/>')


def wall_ocean():
    return ('<defs><linearGradient id="o" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#9ED8F5"/><stop offset="0.45" stop-color="#5FB4E6"/><stop offset="0.46" stop-color="#1F78B4"/><stop offset="1" stop-color="#0B3F6E"/></linearGradient></defs>'
            '<rect width="280" height="597" fill="url(#o)"/>'
            + ''.join(f'<rect x="{(i * 47) % 260}" y="{290 + (i * 37) % 280}" width="18" height="3" fill="#fff" opacity="0.18"/>' for i in range(22)) +
            '<rect x="180" y="250" width="70" height="25" fill="#E8D9A8"/><rect x="205" y="200" width="6" height="50" fill="#7A5A3A"/><rect x="190" y="190" width="36" height="14" fill="#4E9A3A"/>')


def wall_gradient(a, b, c):
    return (f'<defs><linearGradient id="g" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="{a}"/><stop offset="0.5" stop-color="{b}"/><stop offset="1" stop-color="{c}"/></linearGradient>'
            f'<radialGradient id="r" cx="0.25" cy="0.2" r="0.7"><stop offset="0" stop-color="#fff" stop-opacity="0.45"/><stop offset="1" stop-color="#fff" stop-opacity="0"/></radialGradient></defs>'
            f'<rect width="280" height="597" fill="url(#g)"/><rect width="280" height="597" fill="url(#r)"/>')


WALLS = [wall_plains(), wall_night(), wall_sunset(), wall_ocean(),
         wall_gradient('#A1C4FD', '#C2E9FB', '#E0F7FA'), wall_gradient('#FBC2EB', '#A6C1EE', '#8EC5FC')]


def png(svg, w, h, ss=2):
    data = cairosvg.svg2png(bytestring=svg.encode('utf-8'), output_width=w * ss, output_height=h * ss)
    return Image.open(io.BytesIO(data)).convert('RGBA').resize((w, h), Image.LANCZOS)


def save(img, *parts):
    path = os.path.join(ROOT, *parts)
    os.makedirs(os.path.dirname(path), exist_ok=True)
    img.save(path, optimize=True)


import sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import ios_icons
ONLY = set(sys.argv[1:])  # ex. : python3 tools/gen_ui_assets.py compass voicememos (ces icônes seulement)
for app, (ic, filled, top, bottom, fg) in APPS.items():
    if ONLY and app not in ONLY:
        continue
    # Icônes style iOS (pictogrammes pleins, icônes illustrées) : voir tools/ios_icons.py.
    save(ios_icons.icon(app), 'icons', app + '.png')
    save(ios_icons.icon(app, dark=True), 'icons', 'dark', app + '.png')
if ONLY:
    print('ok', sorted(ONLY))
    sys.exit(0)
for name, d in G.items():
    save(png(svg_glyph(d, filled=name in FILLED), 64, 64), 'glyphs', name + '.png')
for i, body in enumerate(WALLS):
    svg = f'<svg xmlns="http://www.w3.org/2000/svg" width="{WW}" height="{WH}" viewBox="0 0 280 597" preserveAspectRatio="none">{body}</svg>'
    save(png(svg, WW, WH, 1).convert('RGB'), 'wallpapers', f'{i}.png')
print('ok', os.path.abspath(ROOT))
