package fr.zeffut.mcphone.client.music;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Locale;

/** Lecture des étiquettes (titre, artiste, album, pochette) et de la durée des fichiers audio. */
public final class Tags {
    public String title, artist, album;
    public double duration;
    public byte[] cover;

    private Tags() {}

    public static Tags read(Path file) {
        Tags t = new Tags();
        String name = file.getFileName().toString();
        String ext = Decoder.ext(name);
        try {
            switch (ext) {
                case "mp3" -> { t.id3(file); t.duration = mp3Duration(file); }
                case "ogg", "oga" -> t.ogg(file);
                default -> {
                    try (Decoder d = Decoder.open(file)) { t.duration = d.duration(); }
                }
            }
        } catch (Exception ignored) { }
        // Sans étiquettes : « Artiste - Titre.mp3 » ou le nom du fichier.
        String base = name.contains(".") ? name.substring(0, name.lastIndexOf('.')) : name;
        base = base.replace('_', ' ').trim();
        if (blank(t.title)) {
            int dash = base.indexOf(" - ");
            if (dash > 0) {
                if (blank(t.artist)) t.artist = base.substring(0, dash).trim();
                t.title = base.substring(dash + 3).trim();
            } else t.title = base;
        }
        if (blank(t.artist)) t.artist = fr.zeffut.mcphone.client.ui.I18n.tr("Mes sons");
        if (t.cover == null) t.cover = sidecarCover(file.getParent());
        return t;
    }

    static boolean blank(String s) { return s == null || s.isBlank(); }

    private static byte[] sidecarCover(Path dir) {
        if (dir == null) return null;
        for (String n : new String[]{"cover.jpg", "cover.png", "folder.jpg", "folder.png", "front.jpg"}) {
            Path p = dir.resolve(n);
            try { if (Files.isRegularFile(p) && Files.size(p) < 4_000_000) return Files.readAllBytes(p); } catch (Exception ignored) { }
        }
        return null;
    }

    /** Pochette décodée et réduite (côté max 300 px), ou null. */
    public static BufferedImage image(byte[] bytes) {
        if (bytes == null) return null;
        try {
            BufferedImage img = ImageIO.read(new ByteArrayInputStream(bytes));
            if (img == null) return null;
            int s = 300;
            if (img.getWidth() <= s && img.getHeight() <= s && img.getType() == BufferedImage.TYPE_INT_ARGB) return img;
            double k = Math.min(1, s / (double) Math.max(img.getWidth(), img.getHeight()));
            int w = Math.max(1, (int) (img.getWidth() * k)), h = Math.max(1, (int) (img.getHeight() * k));
            BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            java.awt.Graphics2D g = out.createGraphics();
            g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(img, 0, 0, w, h, null);
            g.dispose();
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    // ---- ID3v2 ------------------------------------------------------------------------------------

    private void id3(Path file) throws Exception {
        try (InputStream in = new BufferedInputStream(Files.newInputStream(file))) {
            byte[] h = in.readNBytes(10);
            if (h.length < 10 || h[0] != 'I' || h[1] != 'D' || h[2] != '3') { id3v1(file); return; }
            int ver = h[3];
            int size = synchsafe(h, 6);
            if (size > 20_000_000) return;
            byte[] tag = in.readNBytes(size);
            if ((h[5] & 0x80) != 0 && ver < 4) tag = unsync(tag);
            int p = 0;
            if ((h[5] & 0x40) != 0 && ver >= 3) { // en-tête étendu
                int ext = ver == 4 ? synchsafe(tag, 0) : be32(tag, 0) + 4;
                p = Math.max(0, ext);
            }
            boolean v22 = ver == 2;
            int idLen = v22 ? 3 : 4, hdr = v22 ? 6 : 10;
            while (p + hdr <= tag.length) {
                String id = new String(tag, p, idLen, StandardCharsets.ISO_8859_1);
                if (id.charAt(0) == 0) break;
                int fs = v22 ? ((tag[p + 3] & 0xFF) << 16 | (tag[p + 4] & 0xFF) << 8 | (tag[p + 5] & 0xFF))
                        : ver == 4 ? synchsafe(tag, p + 4) : be32(tag, p + 4);
                int start = p + hdr;
                if (fs <= 0 || start + fs > tag.length) break;
                switch (id) {
                    case "TIT2", "TT2" -> title = text(tag, start, fs);
                    case "TPE1", "TP1" -> artist = text(tag, start, fs);
                    case "TALB", "TAL" -> album = text(tag, start, fs);
                    case "APIC", "PIC" -> { if (cover == null) cover = apic(tag, start, fs, v22); }
                    default -> { }
                }
                p = start + fs;
            }
        }
        if (blank(title)) id3v1(file);
    }

    private void id3v1(Path file) {
        try (RandomAccessFile f = new RandomAccessFile(file.toFile(), "r")) {
            if (f.length() < 128) return;
            f.seek(f.length() - 128);
            byte[] b = new byte[128];
            f.readFully(b);
            if (b[0] != 'T' || b[1] != 'A' || b[2] != 'G') return;
            title = latin(b, 3, 30);
            if (blank(artist)) artist = latin(b, 33, 30);
            if (blank(album)) album = latin(b, 63, 30);
        } catch (Exception ignored) { }
    }

    private static String latin(byte[] b, int off, int len) {
        int e = off;
        while (e < off + len && b[e] != 0) e++;
        return new String(b, off, e - off, StandardCharsets.ISO_8859_1).trim();
    }

    private static byte[] unsync(byte[] b) {
        ByteArrayOutputStream o = new ByteArrayOutputStream(b.length);
        for (int i = 0; i < b.length; i++) {
            o.write(b[i]);
            if ((b[i] & 0xFF) == 0xFF && i + 1 < b.length && b[i + 1] == 0) i++;
        }
        return o.toByteArray();
    }

    private static Charset charset(int enc) {
        return switch (enc) {
            case 1 -> StandardCharsets.UTF_16;
            case 2 -> StandardCharsets.UTF_16BE;
            case 3 -> StandardCharsets.UTF_8;
            default -> StandardCharsets.ISO_8859_1;
        };
    }

    private static String text(byte[] b, int off, int len) {
        if (len < 1) return null;
        String s = new String(b, off + 1, len - 1, charset(b[off]));
        int z = s.indexOf('\0');
        if (z >= 0) s = s.substring(0, z);
        return s.trim();
    }

    /** Fin d'une chaîne terminée par zéro (1 ou 2 octets selon l'encodage). */
    private static int skipString(byte[] b, int p, int end, int enc) {
        boolean wide = enc == 1 || enc == 2;
        while (p < end) {
            if (wide) {
                if (p + 1 < end && b[p] == 0 && b[p + 1] == 0) return p + 2;
                p += 2;
            } else {
                if (b[p] == 0) return p + 1;
                p++;
            }
        }
        return end;
    }

    private static byte[] apic(byte[] b, int off, int len, boolean v22) {
        int end = off + len;
        int enc = b[off];
        int p = off + 1;
        if (v22) p += 3; // format d'image sur 3 lettres
        else p = skipString(b, p, end, 0); // type MIME
        p++; // type d'image
        p = skipString(b, p, end, enc); // description
        if (p >= end) return null;
        byte[] out = new byte[end - p];
        System.arraycopy(b, p, out, 0, out.length);
        return out;
    }

    private static int synchsafe(byte[] b, int o) {
        return (b[o] & 0x7F) << 21 | (b[o + 1] & 0x7F) << 14 | (b[o + 2] & 0x7F) << 7 | (b[o + 3] & 0x7F);
    }

    private static int be32(byte[] b, int o) {
        return (b[o] & 0xFF) << 24 | (b[o + 1] & 0xFF) << 16 | (b[o + 2] & 0xFF) << 8 | (b[o + 3] & 0xFF);
    }

    private static int le32(byte[] b, int o) {
        return (b[o] & 0xFF) | (b[o + 1] & 0xFF) << 8 | (b[o + 2] & 0xFF) << 16 | (b[o + 3] & 0xFF) << 24;
    }

    /** Durée exacte d'un MP3 (parcours des en-têtes de trames, sans décoder). */
    public static double mp3Duration(Path file) {
        double ms = 0;
        try (InputStream in = new BufferedInputStream(Files.newInputStream(file), 64 * 1024)) {
            javazoom.jl.decoder.Bitstream bs = new javazoom.jl.decoder.Bitstream(in);
            for (int i = 0; i < 2_000_000; i++) {
                javazoom.jl.decoder.Header h = bs.readFrame();
                if (h == null) break;
                ms += h.ms_per_frame();
                bs.closeFrame();
            }
            bs.close();
        } catch (Exception ignored) { }
        return ms / 1000.0;
    }

    // ---- OGG Vorbis -------------------------------------------------------------------------------

    private void ogg(Path file) throws Exception {
        long size = Files.size(file);
        // Les deux premiers paquets (identification + commentaires) : on lit le début du fichier.
        byte[] head;
        try (InputStream in = Files.newInputStream(file)) { head = in.readNBytes((int) Math.min(size, 4_000_000)); }
        ByteArrayOutputStream packet = new ByteArrayOutputStream();
        int p = 0, packets = 0, rate = 0;
        while (p + 27 <= head.length && packets < 2) {
            if (head[p] != 'O' || head[p + 1] != 'g' || head[p + 2] != 'g' || head[p + 3] != 'S') break;
            int segs = head[p + 26] & 0xFF;
            int dataStart = p + 27 + segs;
            int q = dataStart;
            for (int i = 0; i < segs && packets < 2; i++) {
                int l = head[p + 27 + i] & 0xFF;
                if (q + l > head.length) break;
                packet.write(head, q, l);
                q += l;
                if (l < 255) {
                    byte[] pk = packet.toByteArray();
                    packet.reset();
                    if (packets == 0 && pk.length >= 16 && pk[0] == 1) rate = le32(pk, 12);
                    if (packets == 1 && pk.length > 7 && pk[0] == 3) comments(pk, 7);
                    packets++;
                }
            }
            int total = 0;
            for (int i = 0; i < segs; i++) total += head[p + 27 + i] & 0xFF;
            p = dataStart + total;
        }
        // Durée : position du dernier échantillon (dernière page) / fréquence.
        if (rate > 0) {
            try (RandomAccessFile f = new RandomAccessFile(file.toFile(), "r")) {
                int n = (int) Math.min(size, 65536);
                byte[] tail = new byte[n];
                f.seek(size - n);
                f.readFully(tail);
                for (int i = n - 27; i >= 0; i--) {
                    if (tail[i] == 'O' && tail[i + 1] == 'g' && tail[i + 2] == 'g' && tail[i + 3] == 'S') {
                        long gp = 0;
                        for (int k = 7; k >= 0; k--) gp = gp << 8 | (tail[i + 6 + k] & 0xFF);
                        if (gp > 0) { duration = gp / (double) rate; break; }
                    }
                }
            }
        }
    }

    private void comments(byte[] pk, int p) {
        int vendor = le32(pk, p);
        p += 4 + vendor;
        if (p + 4 > pk.length) return;
        int n = le32(pk, p);
        p += 4;
        for (int i = 0; i < n && p + 4 <= pk.length; i++) {
            int l = le32(pk, p);
            p += 4;
            if (l < 0 || p + l > pk.length) return;
            String c = new String(pk, p, l, StandardCharsets.UTF_8);
            p += l;
            int eq = c.indexOf('=');
            if (eq <= 0) continue;
            String k = c.substring(0, eq).toUpperCase(Locale.ROOT), v = c.substring(eq + 1).trim();
            switch (k) {
                case "TITLE" -> title = v;
                case "ARTIST" -> { if (blank(artist)) artist = v; }
                case "ALBUM" -> album = v;
                case "METADATA_BLOCK_PICTURE" -> { if (cover == null) cover = flacPicture(v); }
                case "COVERART" -> { if (cover == null) try { cover = Base64.getDecoder().decode(v); } catch (Exception ignored) { } }
                default -> { }
            }
        }
    }

    private static byte[] flacPicture(String b64) {
        try {
            byte[] b = Base64.getDecoder().decode(b64);
            int p = 4;
            int ml = be32(b, p); p += 4 + ml;
            int dl = be32(b, p); p += 4 + dl;
            p += 16;
            int len = be32(b, p); p += 4;
            if (len <= 0 || p + len > b.length) return null;
            byte[] out = new byte[len];
            System.arraycopy(b, p, out, 0, len);
            return out;
        } catch (Exception e) {
            return null;
        }
    }
}
