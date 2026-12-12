package fr.zeffut.mcphone.client.net;

import org.jcodec.codecs.h264.H264Decoder;
import org.jcodec.codecs.h264.H264Encoder;
import org.jcodec.codecs.h264.encode.RateControl;
import org.jcodec.codecs.h264.io.model.SliceType;
import org.jcodec.common.model.ColorSpace;
import org.jcodec.common.model.Picture;
import org.jcodec.common.model.Size;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.nio.ByteBuffer;

/**
 * Vidéo des FaceTime en H.264 (jcodec, pur Java) : on n'envoie que ce qui change d'une image à l'autre,
 * environ trois fois moins lourd que des JPEG à qualité égale.
 *
 * Contenu d'une trame vidéo (type 2) :
 *  - JPEG (commence par 0xFF) : anciennes versions du mod ;
 *  - [0x00]['H'][version] : « je sais lire le H.264 » (envoyé régulièrement ; ignoré par les anciennes versions) ;
 *  - [0x00]['K'] : « envoie-moi une image complète » (perte de paquets, arrivée en cours d'appel) ;
 *  - [0x01][n° image u16][clé 0/1][flux H.264 Annex B].
 */
public final class VideoCodec {
    public static final byte CTRL = 0, H264 = 1;
    /** « Je lis le H.264 » (v1) ; v2 = et l'Opus pour la voix. */
    public static final byte[] HELLO = {CTRL, 'H', 2};

    public static int helloVersion(byte[] p) { return p.length >= 3 ? p[2] & 0xFF : 1; }
    public static final byte[] KEY_REQUEST = {CTRL, 'K'};

    private VideoCodec() {}

    public static boolean isHello(byte[] p) { return p.length >= 2 && p[0] == CTRL && p[1] == 'H'; }

    public static boolean isKeyRequest(byte[] p) { return p.length >= 2 && p[0] == CTRL && p[1] == 'K'; }

    public static boolean isH264(byte[] p) { return p.length > 4 && p[0] == H264; }

    /** Dimensions multiples de 16 (exigé par l'encodeur) pour une hauteur donnée, au format de l'image. */
    static int align(int v) { return Math.max(16, (v + 8) / 16 * 16); }

    // ---- Encodeur -----------------------------------------------------------------------------------

    public static final class Encoder {
        private H264Encoder enc;
        private int w, h, qp = 28, seq;
        private volatile boolean forceKey = true;
        private long lastKey;
        private int sinceKey;

        public void requestKey() { forceKey = true; }

        public void setQp(int qp) { this.qp = Math.max(18, Math.min(42, qp)); }

        public int qp() { return qp; }

        /** Encode une image (redimensionnée à la hauteur demandée). */
        public synchronized byte[] encode(BufferedImage img, int height) {
            int th = align(height), tw = align((int) Math.round((double) img.getWidth() * height / img.getHeight()));
            if (enc == null || tw != w || th != h) {
                w = tw;
                h = th;
                enc = new H264Encoder(new RateControl() {
                    @Override public int startPicture(Size sz, int maxSize, SliceType t) { return qp; }
                    @Override public int initialQpDelta() { return 0; }
                    @Override public int accept(int bits) { return 0; }
                });
                enc.setKeyInterval(256); // borne du numéro d'image H.264 ; on force une image complète bien avant
                forceKey = true;
            }
            Picture yuv = toYuv(img, w, h);
            long now = System.currentTimeMillis();
            boolean key = forceKey || now - lastKey > 4000 || sinceKey >= 200; // image complète régulière : rattrapage après perte
            ByteBuffer out = ByteBuffer.allocate(w * h * 3 / 2 + 4096);
            // doEncodeFrame directement : encodePFrame de jcodec marque à tort ses images P comme « IDR ».
            ByteBuffer data = key ? enc.doEncodeFrame(yuv, out, true, 0, SliceType.I)
                    : enc.doEncodeFrame(yuv, out, false, sinceKey + 1, SliceType.P);
            if (key) { forceKey = false; lastKey = now; sinceKey = 0; } else sinceKey++;
            byte[] frame = new byte[4 + data.remaining()];
            int n = seq = (seq + 1) & 0xFFFF;
            frame[0] = H264;
            frame[1] = (byte) (n >> 8);
            frame[2] = (byte) n;
            frame[3] = (byte) (key ? 1 : 0);
            data.get(frame, 4, data.remaining());
            return frame;
        }
    }

    // ---- Décodeur -----------------------------------------------------------------------------------

    public static final class Decoder {
        private H264Decoder dec = new H264Decoder();
        private int last = -1;
        private boolean synced;
        private byte[][] buf;
        private int bw, bh;

        /** Image décodée, ou null (perte détectée / pas encore d'image complète : needKey() devient vrai). */
        public BufferedImage decode(byte[] p) {
            int n = ((p[1] & 0xFF) << 8) | (p[2] & 0xFF);
            boolean key = p[3] == 1;
            boolean gap = last >= 0 && n != ((last + 1) & 0xFFFF);
            last = n;
            if (key) { dec = new H264Decoder(); synced = true; }
            else if (gap || !synced) { synced = false; return null; }
            try {
                ByteBuffer data = ByteBuffer.wrap(p, 4, p.length - 4);
                // Taille max raisonnable : 1024 x 1024.
                if (buf == null) { bw = 1024; bh = 1024; buf = Picture.create(bw, bh, ColorSpace.YUV420J).getData(); }
                Picture pic = dec.decodeFrame(data, buf);
                if (pic == null) { synced = false; return null; }
                return toImage(pic);
            } catch (Exception e) {
                synced = false;
                return null;
            }
        }

        public boolean needKey() { return !synced; }
    }

    // ---- Conversions --------------------------------------------------------------------------------

    /** RGB → YUV 4:2:0 (plein échelle, comme le JPEG), en redimensionnant par moyenne de zones. */
    static Picture toYuv(BufferedImage img, int w, int h) {
        int sw = img.getWidth(), sh = img.getHeight();
        int[] src = img.getType() == BufferedImage.TYPE_INT_RGB
                ? ((DataBufferInt) img.getRaster().getDataBuffer()).getData() : img.getRGB(0, 0, sw, sh, null, 0, sw);
        Picture pic = Picture.create(w, h, ColorSpace.YUV420J);
        byte[] Y = pic.getPlaneData(0), U = pic.getPlaneData(1), V = pic.getPlaneData(2);
        int[] rr = new int[w * h], gg = new int[w * h], bb = new int[w * h];
        for (int y = 0; y < h; y++) {
            int y0 = y * sh / h, y1 = Math.max(y0 + 1, (y + 1) * sh / h);
            for (int x = 0; x < w; x++) {
                int x0 = x * sw / w, x1 = Math.max(x0 + 1, (x + 1) * sw / w);
                int r = 0, g = 0, b = 0, c = 0;
                // Moyenne de quelques points de la zone (au plus 3 x 3) : moins de crénelage, image plus douce à encoder.
                int stepY = Math.max(1, (y1 - y0) / 3), stepX = Math.max(1, (x1 - x0) / 3);
                for (int yy = y0; yy < y1; yy += stepY) {
                    int row = Math.min(sh - 1, yy) * sw;
                    for (int xx = x0; xx < x1; xx += stepX) {
                        int p = src[row + Math.min(sw - 1, xx)];
                        r += (p >> 16) & 255; g += (p >> 8) & 255; b += p & 255; c++;
                    }
                }
                int i = y * w + x;
                rr[i] = r / c; gg[i] = g / c; bb[i] = b / c;
                Y[i] = (byte) (clamp((77 * rr[i] + 150 * gg[i] + 29 * bb[i]) >> 8) - 128);
            }
        }
        int cw = w / 2;
        for (int y = 0; y < h / 2; y++) {
            for (int x = 0; x < cw; x++) {
                int i0 = 2 * y * w + 2 * x, i1 = i0 + 1, i2 = i0 + w, i3 = i2 + 1;
                int r = (rr[i0] + rr[i1] + rr[i2] + rr[i3]) >> 2, g = (gg[i0] + gg[i1] + gg[i2] + gg[i3]) >> 2, b = (bb[i0] + bb[i1] + bb[i2] + bb[i3]) >> 2;
                U[y * cw + x] = (byte) (clamp(((-43 * r - 85 * g + 128 * b) >> 8) + 128) - 128);
                V[y * cw + x] = (byte) (clamp(((128 * r - 107 * g - 21 * b) >> 8) + 128) - 128);
            }
        }
        return pic;
    }

    static BufferedImage toImage(Picture pic) {
        int w = pic.getWidth(), h = pic.getHeight();
        if (pic.getCrop() != null) { w = pic.getCrop().getWidth(); h = pic.getCrop().getHeight(); }
        int stride = pic.getPlaneWidth(0), cstride = pic.getPlaneWidth(1);
        byte[] Y = pic.getPlaneData(0), U = pic.getPlaneData(1), V = pic.getPlaneData(2);
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        int[] dst = ((DataBufferInt) out.getRaster().getDataBuffer()).getData();
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int yy = Y[y * stride + x] + 128;
                int ci = (y >> 1) * cstride + (x >> 1);
                int u = U[ci], v = V[ci];
                int r = clamp(yy + ((359 * v) >> 8)), g = clamp(yy - ((88 * u + 183 * v) >> 8)), b = clamp(yy + ((454 * u) >> 8));
                dst[y * w + x] = (r << 16) | (g << 8) | b;
            }
        }
        return out;
    }

    private static int clamp(int v) { return v < 0 ? 0 : v > 255 ? 255 : v; }
}
