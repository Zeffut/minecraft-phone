package fr.zeffut.mcphone.client.net;

import fr.zeffut.mcphone.PhoneMod;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.SourceDataLine;

/** Lecture d'un message vocal (µ-law 16 kHz) sur le haut-parleur. */
public final class VoicemailPlayer {
    private static final AudioFormat FORMAT = new AudioFormat(VoiceIO.RATE_LOW, 16, 1, true, false);
    private volatile long current = -1, requested = -1;
    private volatile int generation;
    private volatile long startedAt;
    private volatile int total;

    /** Message en cours de chargement ou de lecture ? */
    public boolean playing(long id) { return current == id || requested == id; }

    /** Avancement de la lecture (0..1). */
    public float progress(long id) {
        if (current != id || total <= 0) return 0;
        return Math.min(1f, (System.currentTimeMillis() - startedAt) / (total * 1000f / VoiceIO.RATE_LOW));
    }

    void request(long id) { stop(); requested = id; }

    public void stop() {
        generation++;
        current = -1;
        requested = -1;
    }

    void play(long id, byte[] ulaw) {
        if (requested != id) return;
        requested = -1;
        current = id;
        total = ulaw.length;
        int gen = ++generation;
        Thread t = new Thread(() -> {
            SourceDataLine line = null;
            try {
                line = fr.zeffut.mcphone.client.music.AudioOut.line(FORMAT);
                line.open(FORMAT, VoiceIO.RATE_LOW / 5 * 2);
                line.start();
                startedAt = System.currentTimeMillis();
                byte[] pcm = new byte[VoiceIO.FRAME_LOW * 2];
                for (int off = 0; off < ulaw.length && generation == gen; off += VoiceIO.FRAME_LOW) {
                    int n = Math.min(VoiceIO.FRAME_LOW, ulaw.length - off);
                    for (int i = 0; i < n; i++) {
                        short s = VoiceIO.ulawDecode(ulaw[off + i]);
                        pcm[i * 2] = (byte) s;
                        pcm[i * 2 + 1] = (byte) (s >> 8);
                    }
                    line.write(pcm, 0, n * 2);
                }
                if (generation == gen) line.drain();
            } catch (Throwable e) {
                PhoneMod.LOG.warn("Lecture du message vocal impossible", e);
            } finally {
                if (line != null) { line.stop(); line.close(); }
                if (generation == gen) current = -1;
            }
        }, "mcphone-messagerie-lecture");
        t.setDaemon(true);
        t.start();
    }
}
