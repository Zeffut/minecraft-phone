#!/usr/bin/env python3
"""Analyse du banc à deux clients : qualité du son reçu (WAV) et planche des captures.

Pour chaque WAV (ce qu'un client a entendu pendant un appel), le faux micro de l'autre émet une sinusoïde pure
(440 ou 660 Hz) modulée lentement, 3 s sur 4. On mesure :
- trous : silences > 15 ms au milieu d'une période de parole (coupures audibles) ;
- clics : sauts d'échantillon anormalement grands par rapport à la sinusoïde attendue ;
- bruit : énergie hors de la fréquence attendue (SNR en dB) — révèle le bruit de quantification / l'aliasing.
"""
import sys, glob, os, wave
import numpy as np

out = sys.argv[1] if len(sys.argv) > 1 else "build/duo"


def analyze(path):
    with wave.open(path) as w:
        rate = w.getframerate()
        x = np.frombuffer(w.readframes(w.getnframes()), dtype=np.int16).astype(np.float64)
    if len(x) < rate:
        return f"{os.path.basename(path)} : trop court ({len(x)/rate:.1f} s)"
    dur = len(x) / rate
    # Enveloppe par blocs de 5 ms
    blk = rate // 200
    n = len(x) // blk
    env = np.sqrt((x[: n * blk].reshape(n, blk) ** 2).mean(axis=1))
    talking = env > 200
    # Trous : silences courts (< 600 ms) entourés de parole (les vraies pauses du faux micro font 1 s).
    holes, i = [], 0
    while i < n:
        if not talking[i]:
            j = i
            while j < n and not talking[j]:
                j += 1
            if i > 0 and j < n and 3 <= (j - i) <= 120:
                holes.append((j - i) * 5)
            i = j
        else:
            i += 1
    # Fréquence dominante et SNR sur les blocs de parole (FFT par fenêtres de 100 ms)
    win = rate // 10
    snrs, freqs = [], []
    for k in range(0, len(x) - win, win):
        seg = x[k:k + win]
        if np.sqrt((seg ** 2).mean()) < 1500:
            continue
        spec = np.abs(np.fft.rfft(seg * np.hanning(win))) ** 2
        f = np.fft.rfftfreq(win, 1 / rate)
        peak = spec.argmax()
        band = (f > f[peak] * 0.9) & (f < f[peak] * 1.1)  # porteuse + bandes latérales de la modulation
        sig = spec[band].sum()
        noise = spec[~band].sum() + 1e-9
        snrs.append(10 * np.log10(sig / noise))
        freqs.append(f[peak])
    # Clics : dérivée seconde très au-dessus de ce que permet la sinusoïde
    d2 = np.abs(np.diff(x, 2))
    f0 = np.median(freqs) if freqs else 500
    amp = np.percentile(np.abs(x), 99.5)
    limit = amp * (2 * np.pi * f0 / rate) ** 2 * 4 + 400
    clicks = int((d2 > limit).sum())
    return (f"{os.path.basename(path)} : {dur:.1f} s, parole {talking.mean()*100:.0f} %, f={f0:.0f} Hz, "
            f"SNR médian {np.median(snrs) if snrs else 0:.1f} dB (min {min(snrs) if snrs else 0:.1f}), "
            f"trous {len(holes)} (total {sum(holes)} ms), clics {clicks}")


for p in sorted(glob.glob(os.path.join(out, "*.wav"))):
    try:
        print(analyze(p))
    except Exception as e:
        print(p, "erreur", e)

try:
    from PIL import Image
    fs = sorted(glob.glob(os.path.join(out, "*duo-*.png")))
    if fs:
        ims = [Image.open(f).convert("RGB") for f in fs]
        w, h = ims[0].size
        tw, th = w // 2, h // 2
        cols = 4
        sheet = Image.new("RGB", (tw * cols, th * ((len(ims) + cols - 1) // cols)), "white")
        for i, im in enumerate(ims):
            sheet.paste(im.resize((tw, th)), ((i % cols) * tw, (i // cols) * th))
        sheet.save(os.path.join(out, "planche.png"))
        print(len(ims), "captures -> planche.png")
        # Luminosité moyenne de l'écran du téléphone (zone de droite) pour repérer une vidéo trop sombre
        for f, im in zip(fs, ims):
            if "rafale" in f or f.endswith("-a.png"):
                a = np.asarray(im.crop((int(w * 0.62), int(h * 0.15), int(w * 0.95), int(h * 0.95)))).astype(float)
                print(f"  {os.path.basename(f)} : luminosité zone téléphone {a.mean():.0f}")
except ImportError:
    pass
