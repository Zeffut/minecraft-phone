#!/usr/bin/env python3
"""Construit les fichiers de langue à partir des traductions tools/i18n/src/<code>.txt.

Format d'un .txt : « clé|traduction » par ligne, où clé est
  - le texte français (source), ou
  - un numéro de ligne de tools/i18n/src/_index.json (liste figée des textes au moment de la traduction),
  - suivi éventuellement de #one / #few / #many pour les pluriels (langues slaves),
  - ou une clé Minecraft complète (key.mcphone.toggle…).
Les clés existantes du .json qui ne sont pas des textes du téléphone sont gardées.
Usage : python3 -I tools/i18n/build.py
"""
import json, os

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
LANG = os.path.join(ROOT, 'common', 'src', 'main', 'resources', 'assets', 'mcphone', 'lang')
PREFIX = 'mcphone.t.'
index = json.load(open(os.path.join(HERE, 'src', '_index.json'), encoding='utf-8'))

for f in sorted(os.listdir(os.path.join(HERE, 'src'))):
    if not f.endswith('.txt'):
        continue
    code = f[:-4]
    path = os.path.join(LANG, code + '.json')
    data = json.load(open(path, encoding='utf-8')) if os.path.exists(path) else {}
    data = {k: v for k, v in data.items() if not k.startswith(PREFIX)}
    for n, line in enumerate(open(os.path.join(HERE, 'src', f), encoding='utf-8'), 1):
        line = line.rstrip('\n')
        if not line.strip() or line.startswith('//'):
            continue
        k, sep, v = line.partition('|')
        if not sep:
            raise SystemExit(f'{f}:{n}: pas de « | »')
        k = k.strip()
        suffix = ''
        if '#' in k and not k.startswith('key.'):
            k, suffix = k.split('#', 1)
            suffix = '#' + suffix
        if k.startswith('key.'):
            data[k] = v
        else:
            src = index[int(k)] if k.isdigit() else k
            data[PREFIX + src + suffix] = v
    json.dump(data, open(path, 'w', encoding='utf-8'), ensure_ascii=False, indent=2)
    open(path, 'a', encoding='utf-8').write('\n')
    print(code, len([k for k in data if k.startswith(PREFIX)]))
