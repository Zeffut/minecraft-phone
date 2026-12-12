package fr.zeffut.mcphone.client.music;

import fr.zeffut.mcphone.client.ui.I18n;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/** Décodeur audio vers du PCM 16 bits signé entrelacé. */
public interface Decoder extends AutoCloseable {
    int rate();

    int channels();

    /** Remplit {@code out} (échantillons entrelacés) ; renvoie le nombre d'échantillons écrits, -1 à la fin. */
    int read(short[] out) throws IOException;

    /** Va à la position donnée (secondes). */
    void seek(double sec) throws IOException;

    /** Durée en secondes (0 si inconnue). */
    double duration();

    @Override
    void close();

    static boolean supported(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return n.endsWith(".mp3") || n.endsWith(".ogg") || n.endsWith(".oga") || n.endsWith(".wav") || n.endsWith(".aif") || n.endsWith(".aiff");
    }

    static String ext(String name) {
        int i = name.lastIndexOf('.');
        return i < 0 ? "" : name.substring(i + 1).toLowerCase(Locale.ROOT);
    }

    static Decoder open(Path file) throws IOException {
        String e = ext(file.getFileName().toString());
        return switch (e) {
            case "ogg", "oga" -> new Ogg(Files.readAllBytes(file));
            case "mp3" -> new Mp3(file);
            default -> new Pcm(file);
        };
    }

    static Decoder openOgg(byte[] data) throws IOException { return new Ogg(data); }

    // ---- OGG Vorbis (stb_vorbis, fourni par LWJGL avec le jeu) ----------------------------------

    final class Ogg implements Decoder {
        private ByteBuffer data;
        private long handle;
        private final int rate, channels;
        private final double duration;
        private ShortBuffer tmp;

        Ogg(byte[] bytes) throws IOException {
            data = org.lwjgl.system.MemoryUtil.memAlloc(bytes.length);
            data.put(bytes).flip();
            try (org.lwjgl.system.MemoryStack st = org.lwjgl.system.MemoryStack.stackPush()) {
                IntBuffer err = st.mallocInt(1);
                handle = org.lwjgl.stb.STBVorbis.stb_vorbis_open_memory(data, err, null);
                if (handle == 0) {
                    org.lwjgl.system.MemoryUtil.memFree(data);
                    data = null;
                    throw new IOException(I18n.tr("Fichier OGG illisible (erreur %s)", err.get(0)));
                }
                org.lwjgl.stb.STBVorbisInfo info = org.lwjgl.stb.STBVorbisInfo.malloc(st);
                org.lwjgl.stb.STBVorbis.stb_vorbis_get_info(handle, info);
                rate = info.sample_rate();
                channels = info.channels();
            }
            duration = org.lwjgl.stb.STBVorbis.stb_vorbis_stream_length_in_samples(handle) / (double) rate;
        }

        @Override public int rate() { return rate; }
        @Override public int channels() { return channels; }
        @Override public double duration() { return duration; }

        @Override
        public int read(short[] out) {
            if (handle == 0) return -1;
            if (tmp == null || tmp.capacity() < out.length) {
                if (tmp != null) org.lwjgl.system.MemoryUtil.memFree(tmp);
                tmp = org.lwjgl.system.MemoryUtil.memAllocShort(out.length);
            }
            tmp.clear().limit(out.length - out.length % channels);
            int frames = org.lwjgl.stb.STBVorbis.stb_vorbis_get_samples_short_interleaved(handle, channels, tmp);
            if (frames <= 0) return -1;
            int n = frames * channels;
            tmp.position(0);
            tmp.get(out, 0, n);
            return n;
        }

        @Override
        public void seek(double sec) {
            if (handle != 0) org.lwjgl.stb.STBVorbis.stb_vorbis_seek(handle, (int) Math.max(0, sec * rate));
        }

        @Override
        public void close() {
            if (handle != 0) org.lwjgl.stb.STBVorbis.stb_vorbis_close(handle);
            handle = 0;
            if (data != null) org.lwjgl.system.MemoryUtil.memFree(data);
            data = null;
            if (tmp != null) org.lwjgl.system.MemoryUtil.memFree(tmp);
            tmp = null;
        }
    }

    // ---- MP3 (JLayer, embarqué) ------------------------------------------------------------------

    final class Mp3 implements Decoder {
        private final Path file;
        private InputStream in;
        private javazoom.jl.decoder.Bitstream bs;
        private javazoom.jl.decoder.Decoder dec;
        private int rate, channels;
        private double duration;
        private short[] pending;
        private int pendingPos, pendingLen;

        Mp3(Path file) throws IOException {
            this.file = file;
            reopen();
            // Premier en-tête : format de sortie.
            try {
                javazoom.jl.decoder.Header h = bs.readFrame();
                if (h == null) throw new IOException(I18n.tr("Fichier MP3 vide"));
                rate = h.frequency();
                channels = h.mode() == javazoom.jl.decoder.Header.SINGLE_CHANNEL ? 1 : 2;
                bs.unreadFrame();
            } catch (javazoom.jl.decoder.BitstreamException e) {
                throw new IOException(I18n.tr("Fichier MP3 illisible"), e);
            }
            duration = Tags.mp3Duration(file);
        }

        private void reopen() throws IOException {
            closeStreams();
            in = new BufferedInputStream(Files.newInputStream(file), 64 * 1024);
            bs = new javazoom.jl.decoder.Bitstream(in);
            dec = new javazoom.jl.decoder.Decoder();
            pending = null;
            pendingLen = pendingPos = 0;
        }

        @Override public int rate() { return rate; }
        @Override public int channels() { return channels; }
        @Override public double duration() { return duration; }

        @Override
        public int read(short[] out) throws IOException {
            int n = 0;
            while (n < out.length) {
                if (pendingPos >= pendingLen) {
                    try {
                        javazoom.jl.decoder.Header h = bs.readFrame();
                        if (h == null) break;
                        javazoom.jl.decoder.SampleBuffer sb = (javazoom.jl.decoder.SampleBuffer) dec.decodeFrame(h, bs);
                        bs.closeFrame();
                        pending = sb.getBuffer();
                        pendingLen = sb.getBufferLength();
                        pendingPos = 0;
                        // Flux mono annoncé stéréo (ou inverse) : on s'adapte au format du premier en-tête.
                        int ch = sb.getChannelCount();
                        if (ch != channels) {
                            short[] conv = new short[pendingLen / ch * channels];
                            for (int f = 0; f < pendingLen / ch; f++)
                                for (int c = 0; c < channels; c++) conv[f * channels + c] = pending[f * ch + Math.min(c, ch - 1)];
                            pending = conv;
                            pendingLen = conv.length;
                        }
                    } catch (javazoom.jl.decoder.JavaLayerException | ArrayIndexOutOfBoundsException e) {
                        // Trame corrompue : on passe à la suivante.
                        try { bs.closeFrame(); } catch (Exception ignored) { }
                        pendingLen = pendingPos = 0;
                        continue;
                    }
                }
                int k = Math.min(out.length - n, pendingLen - pendingPos);
                System.arraycopy(pending, pendingPos, out, n, k);
                n += k;
                pendingPos += k;
            }
            return n == 0 ? -1 : n - n % channels;
        }

        @Override
        public void seek(double sec) throws IOException {
            reopen();
            double t = 0;
            try {
                while (t < sec) {
                    javazoom.jl.decoder.Header h = bs.readFrame();
                    if (h == null) break;
                    t += h.ms_per_frame() / 1000.0;
                    bs.closeFrame();
                }
            } catch (javazoom.jl.decoder.BitstreamException e) {
                throw new IOException(e);
            }
        }

        private void closeStreams() {
            try { if (bs != null) bs.close(); } catch (Exception ignored) { }
            try { if (in != null) in.close(); } catch (Exception ignored) { }
            bs = null;
            in = null;
        }

        @Override public void close() { closeStreams(); }
    }

    // ---- WAV / AIFF (Java Sound) ----------------------------------------------------------------

    final class Pcm implements Decoder {
        private final Path file;
        private AudioInputStream in;
        private final int rate, channels;
        private final double duration;
        private byte[] buf = new byte[0];

        Pcm(Path file) throws IOException {
            this.file = file;
            reopen();
            rate = (int) in.getFormat().getSampleRate();
            channels = in.getFormat().getChannels();
            long frames = in.getFrameLength();
            duration = frames > 0 ? frames / (double) rate : 0;
        }

        private void reopen() throws IOException {
            close();
            try {
                AudioInputStream raw = AudioSystem.getAudioInputStream(new BufferedInputStream(Files.newInputStream(file)));
                AudioFormat f = raw.getFormat();
                AudioFormat target = new AudioFormat(f.getSampleRate(), 16, f.getChannels(), true, false);
                in = AudioSystem.getAudioInputStream(target, raw);
            } catch (javax.sound.sampled.UnsupportedAudioFileException e) {
                throw new IOException(I18n.tr("Format audio non pris en charge"), e);
            }
        }

        @Override public int rate() { return rate; }
        @Override public int channels() { return channels; }
        @Override public double duration() { return duration; }

        @Override
        public int read(short[] out) throws IOException {
            int bytes = (out.length - out.length % channels) * 2;
            if (buf.length < bytes) buf = new byte[bytes];
            int n = in.readNBytes(buf, 0, bytes);
            if (n <= 0) return -1;
            int s = n / 2;
            for (int i = 0; i < s; i++) out[i] = (short) ((buf[2 * i] & 0xFF) | (buf[2 * i + 1] << 8));
            return s - s % channels;
        }

        @Override
        public void seek(double sec) throws IOException {
            reopen();
            long skip = (long) (sec * rate) * channels * 2;
            in.skipNBytes(Math.min(skip, Math.max(0, (long) (duration * rate) * channels * 2)));
        }

        @Override
        public void close() {
            try { if (in != null) in.close(); } catch (Exception ignored) { }
            in = null;
        }
    }

}
