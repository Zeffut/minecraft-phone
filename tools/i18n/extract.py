#!/usr/bin/env python3
"""Liste les textes à traduire du téléphone (tr/trn/N_ dans le code + messages du relais).

Usage : python3 -I tools/i18n/extract.py            -> écrit tools/i18n/strings.json
        python3 -I tools/i18n/extract.py --check    -> liste les traductions manquantes par langue
Les traductions vivent dans common/src/main/resources/assets/mcphone/lang/<code>.json,
sous la clé "mcphone.t.<texte français>" (pluriels : "<forme plurielle>#one|few|many").
"""
import json, os, re, sys

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
SRC = os.path.join(ROOT, 'common', 'src', 'main', 'java')
LANG = os.path.join(ROOT, 'common', 'src', 'main', 'resources', 'assets', 'mcphone', 'lang')
HERE = os.path.dirname(os.path.abspath(__file__))
PREFIX = 'mcphone.t.'
LIT = r'"((?:[^"\\]|\\.)*)"'

def unescape(s):
    return json.loads('"' + s + '"')

def extract():
    keys, plurals = {}, {}
    for d, _, files in os.walk(SRC):
        for f in files:
            if not f.endswith('.java') or f == 'I18n.java':
                continue
            src = open(os.path.join(d, f), encoding='utf-8').read()
            rel = os.path.relpath(os.path.join(d, f), SRC)
            for m in re.finditer(r'(?:(?<![\w.])|(?<=I18n\.))(?:tr|N_|trMsg)\(\s*' + LIT, src):
                keys.setdefault(unescape(m.group(1)), rel)
            for m in re.finditer(r'(?:(?<![\w.])|(?<=I18n\.))trn\([^,]+,\s*' + LIT + r'\s*,\s*' + LIT, src):
                one, other = unescape(m.group(1)), unescape(m.group(2))
                keys.setdefault(one, rel); keys.setdefault(other, rel)
                plurals[other] = one
    server = os.path.join(HERE, 'server-strings.txt')
    for line in open(server, encoding='utf-8'):
        line = line.rstrip('\n')
        if line and not line.startswith('#'):
            keys.setdefault(line, 'backend')
    return keys, plurals

def main():
    keys, plurals = extract()
    if '--check' in sys.argv:
        en = json.load(open(os.path.join(LANG, 'en_us.json'), encoding='utf-8'))
        for f in sorted(os.listdir(LANG)):
            if f == 'fr_fr.json':
                continue
            d = json.load(open(os.path.join(LANG, f), encoding='utf-8'))
            miss = [k for k in keys if PREFIX + k not in d]
            print(f'{f}: {len(miss)} manquant(s)' + ('' if not miss else ' — ' + ' | '.join(miss[:8])))
            ph = lambda t: sorted(re.findall(r'%(?:\d\$)?([sd%])', t))
            fmt = [k for k in keys if PREFIX + k in d and ph(k) != ph(d[PREFIX + k])]
            fmt += [k + '#' + c for k in plurals for c in ('one', 'few', 'many') if PREFIX + k + '#' + c in d and ph(k) != ph(d[PREFIX + k + '#' + c])]
            for k in fmt:
                print(f'  ! placeholders différents : {k!r} -> {d[PREFIX + k]!r}')
        return
    out = {'strings': sorted(keys), 'plurals': plurals}
    json.dump(out, open(os.path.join(HERE, 'strings.json'), 'w', encoding='utf-8'), ensure_ascii=False, indent=1)
    print(len(keys), 'textes,', len(plurals), 'pluriels')

main()
