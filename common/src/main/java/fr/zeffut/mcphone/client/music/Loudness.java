package fr.zeffut.mcphone.client.music;

import fr.zeffut.mcphone.client.data.PhoneData;

/**
 * Volume normalisé : ramène chaque son (morceaux, disques, son partagé d'un ami) vers un même niveau d'écoute,
 * comme les plateformes de streaming (~ -14 dB). Le gain descend vite (pas de son qui explose) et remonte doucement.
 * Un limiteur doux évite la saturation quand le gain monte. Une instance par flux.
 */
final class Loudness {
    private static final double TARGET = 0.2, MIN_GAIN = 0.3, MAX_GAIN = 4, GATE = 0.003;
    private double level = -1, gain = 1;
    private long blocks;

    static boolean enabled() { return PhoneData.get().settings.normalizeVolume; }

    /** Gain à appliquer à ce bloc d'échantillons (entrelacés, 16 bits). */
    float next(short[] b, int n) {
        if (!enabled()) {
            gain += (1 - gain) * 0.05;
            return (float) gain;
        }
        double sum = 0;
        for (int i = 0; i < n; i++) sum += (double) b[i] * b[i];
        double rms = Math.sqrt(sum / Math.max(1, n)) / 32768.0;
        if (rms > GATE) {
            double a = blocks < 40 ? 0.2 : 0.015; // s'adapte vite au début d'un son, puis lentement
            level = level < 0 ? rms : level + (rms - level) * a;
            blocks++;
        }
        double want = level <= 0 ? 1 : Math.max(MIN_GAIN, Math.min(MAX_GAIN, TARGET / level));
        gain += (want - gain) * (want < gain ? 0.25 : 0.03);
        return (float) gain;
    }

    /** Nouveau son : on repart de zéro. */
    void reset() { level = -1; gain = 1; blocks = 0; }

    /** Limiteur doux : au-delà de ~ -2 dB, le signal est arrondi au lieu d'écrêter. */
    static int limit(double v) {
        double a = Math.abs(v);
        if (a <= 26000) return (int) v;
        double c = 26000 + 6700 * Math.tanh((a - 26000) / 6700);
        return (int) Math.copySign(c, v);
    }
}
