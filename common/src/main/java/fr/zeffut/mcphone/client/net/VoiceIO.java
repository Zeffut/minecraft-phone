package fr.zeffut.mcphone.client.net;

import fr.zeffut.mcphone.PhoneMod;
import org.lwjgl.openal.AL10;
import org.lwjgl.openal.ALC10;
import org.lwjgl.openal.ALC11;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.SourceDataLine;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.function.Consumer;

/**
 * Micro (capture OpenAL) et haut-parleur (javax.sound) pour les appels.
 * Qualité « téléphone » : 16 kHz mono, compressé en G.711 µ-law (16 ko/s), trames de 40 ms.
 * Les trames silencieuses ne sont pas envoyées (économise le relais).
 */
public final class VoiceIO {
    public static final int RATE = 16000;
    public static final int FRAME = 640; // 40 ms
    private static final AudioFormat FORMAT = new AudioFormat(RATE, 16, 1, true, false);

    private volatile boolean running;
    private volatile boolean muted;
    private volatile float level; // niveau du micro, 0..1, pour l'animation
    private Thread captureThread, playThread;
    private final BlockingQueue<short[]> playQueue = new ArrayBlockingQueue<>(25);
    private String micError;

    /** Muet dans le téléphone, ou dans Simple Voice Chat s'il est installé. */
    public boolean muted() { return muted || SvcBridge.muted(); }

    public boolean svcMuted() { return SvcBridge.muted(); }

    public void setMuted(boolean m) { muted = m; }

    public float level() { return level; }

    public String micError() { return micError; }

    public void start(Consumer<byte[]> onFrame) {
        if (running) return;
        running = true;
        playQueue.clear();
        captureThread = new Thread(() -> captureLoop(onFrame), "mcphone-micro");
        captureThread.setDaemon(true);
        captureThread.start();
        playThread = new Thread(this::playLoop, "mcphone-hautparleur");
        playThread.setDaemon(true);
        playThread.start();
    }

    public void stop() {
        running = false;
        playQueue.clear();
        level = 0;
    }

    /** Trame µ-law reçue de l'autre participant. */
    public void play(ByteBuffer ulaw) {
        short[] pcm = new short[ulaw.remaining()];
        for (int i = 0; i < pcm.length; i++) pcm[i] = ulawDecode(ulaw.get());
        if (!playQueue.offer(pcm)) { playQueue.poll(); playQueue.offer(pcm); } // retard trop grand : on rattrape
    }

    private void captureLoop(Consumer<byte[]> onFrame) {
        long dev = 0;
        try {
            dev = ALC11.alcCaptureOpenDevice((ByteBuffer) null, RATE, AL10.AL_FORMAT_MONO16, FRAME * 8);
            if (dev == 0) { micError = "Micro introuvable"; return; }
            ALC11.alcCaptureStart(dev);
            ByteBuffer buf = ByteBuffer.allocateDirect(FRAME * 2).order(ByteOrder.nativeOrder());
            ShortBuffer sb = buf.asShortBuffer();
            short[] pcm = new short[FRAME];
            int[] avail = new int[1];
            micError = null;
            while (running) {
                ALC10.alcGetIntegerv(dev, ALC11.ALC_CAPTURE_SAMPLES, avail);
                if (avail[0] < FRAME) { Thread.sleep(5); continue; }
                ALC11.alcCaptureSamples(dev, buf, FRAME);
                sb.rewind();
                sb.get(pcm);
                double sum = 0;
                for (short s : pcm) sum += (double) s * s;
                double rms = Math.sqrt(sum / FRAME) / 32768.0;
                level = (float) Math.min(1, rms * 6);
                if (muted || SvcBridge.muted() || rms < 0.004) continue; // silence
                byte[] out = new byte[FRAME + 1];
                out[0] = 1; // trame audio
                for (int i = 0; i < FRAME; i++) out[i + 1] = ulawEncode(pcm[i]);
                onFrame.accept(out);
            }
        } catch (Throwable e) {
            micError = "Micro indisponible";
            PhoneMod.LOG.warn("Capture du micro impossible", e);
        } finally {
            if (dev != 0) {
                try { ALC11.alcCaptureStop(dev); ALC11.alcCaptureCloseDevice(dev); } catch (Throwable ignored) { }
            }
        }
    }

    private void playLoop() {
        SourceDataLine line = null;
        try {
            line = AudioSystem.getSourceDataLine(FORMAT);
            line.open(FORMAT, RATE / 5 * 2); // 200 ms de tampon
            line.start();
            byte[] bytes = new byte[FRAME * 2];
            while (running) {
                short[] pcm = playQueue.poll(100, java.util.concurrent.TimeUnit.MILLISECONDS);
                if (pcm == null) continue;
                if (bytes.length != pcm.length * 2) bytes = new byte[pcm.length * 2];
                for (int i = 0; i < pcm.length; i++) {
                    bytes[i * 2] = (byte) pcm[i];
                    bytes[i * 2 + 1] = (byte) (pcm[i] >> 8);
                }
                line.write(bytes, 0, bytes.length);
            }
        } catch (Throwable e) {
            PhoneMod.LOG.warn("Haut-parleur indisponible pour l'appel", e);
        } finally {
            if (line != null) { line.stop(); line.close(); }
        }
    }

    // ---- G.711 µ-law --------------------------------------------------------------------------------

    static byte ulawEncode(short sample) {
        int s = sample;
        int sign = (s >> 8) & 0x80;
        if (sign != 0) s = -s;
        if (s > 32635) s = 32635;
        s += 0x84;
        int exponent = 7;
        for (int mask = 0x4000; (s & mask) == 0 && exponent > 0; mask >>= 1) exponent--;
        int mantissa = (s >> (exponent + 3)) & 0x0F;
        return (byte) ~(sign | (exponent << 4) | mantissa);
    }

    static short ulawDecode(byte b) {
        int u = ~b & 0xFF;
        int sign = u & 0x80, exponent = (u >> 4) & 0x07, mantissa = u & 0x0F;
        int s = ((mantissa << 3) + 0x84) << exponent;
        s -= 0x84;
        return (short) (sign != 0 ? -s : s);
    }
}
