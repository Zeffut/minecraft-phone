package fr.zeffut.mcphone.client.net;

import fr.zeffut.mcphone.PhoneMod;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

/**
 * Liaison directe (pair-à-pair, UDP) pour un appel : meilleure latence et meilleure qualité que le relais.
 * Le relais sert seulement à échanger les adresses ; un serveur STUN public donne l'adresse vue d'Internet
 * et les deux côtés « percent » le NAT en s'envoyant des paquets. Tout est chiffré (AES-GCM, clé donnée
 * par le relais pour cet appel). Si la liaison ne s'établit pas ou se coupe, l'appel repasse par le relais.
 */
public final class DirectLink {
    private static final String[][] STUN = {{"stun.l.google.com", "19302"}, {"stun.cloudflare.com", "3478"}};
    private static final int CHUNK = 1100;
    private static final SecureRandom RNG = new SecureRandom();

    private final DatagramSocket socket;
    private final SecretKeySpec key;
    private final BiConsumer<Byte, ByteBuffer> onPacket;
    private final List<InetSocketAddress> candidates = Collections.synchronizedList(new ArrayList<>());
    private volatile InetSocketAddress remote;
    private volatile long lastHeard;
    private volatile boolean closed;
    private int frameId;
    private final Map<Integer, byte[][]> partial = new HashMap<>();

    private DirectLink(byte[] key, BiConsumer<Byte, ByteBuffer> onPacket) throws Exception {
        this.socket = new DatagramSocket(0);
        this.socket.setSoTimeout(250);
        this.key = new SecretKeySpec(key, "AES");
        this.onPacket = onPacket;
    }

    /**
     * Ouvre la liaison et renvoie la liste de nos adresses à transmettre à l'autre (via le relais).
     * Appel bloquant (STUN) : à faire hors du thread de rendu.
     */
    public static DirectLink open(String keyHex, BiConsumer<Byte, ByteBuffer> onPacket, java.util.function.Consumer<List<String>> onCandidates) {
        try {
            DirectLink l = new DirectLink(hex(keyHex), onPacket);
            Thread t = new Thread(() -> l.run(onCandidates), "mcphone-direct");
            t.setDaemon(true);
            t.start();
            return l;
        } catch (Exception e) {
            PhoneMod.LOG.info("Appel direct impossible : {}", e.toString());
            return null;
        }
    }

    public int port() { return socket.getLocalPort(); }

    /** La liaison directe est-elle active (paquets reçus récemment) ? */
    public boolean up() { return remote != null && System.currentTimeMillis() - lastHeard < 2500 && !closed; }

    /** Rien reçu depuis un moment : la liaison faiblit peut-être (on double la voix par le relais, par sécurité). */
    public boolean shaky() { return System.currentTimeMillis() - lastHeard > 700; }

    /** Adresses de l'autre participant ("ip:port"). */
    public void addRemote(List<String> cands) {
        for (String c : cands) {
            int i = c.lastIndexOf(':');
            if (i <= 0) continue;
            try {
                candidates.add(new InetSocketAddress(InetAddress.getByName(c.substring(0, i)), Integer.parseInt(c.substring(i + 1))));
            } catch (Exception ignored) { }
        }
    }

    /** Envoie un paquet (découpé si besoin) ; false si la liaison n'est pas active. */
    public boolean send(byte type, byte[] payload) {
        if (!up()) return false;
        int count = Math.max(1, (payload.length + CHUNK - 1) / CHUNK);
        if (count > 255) return false;
        int id;
        synchronized (this) { id = (frameId = (frameId + 1) & 0xFFFF); }
        java.util.List<byte[]> parts = new java.util.ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int off = i * CHUNK, len = Math.min(CHUNK, payload.length - off);
            ByteBuffer b = ByteBuffer.allocate(5 + len);
            b.put(type).putShort((short) id).put((byte) i).put((byte) count).put(payload, off, len);
            parts.add(b.array());
        }
        if (type == 1 || count <= 2) { for (byte[] p : parts) raw(p, remote); return true; } // son : tout de suite
        // Vidéo : envoi étalé, pour ne pas noyer la voix (et la box) sous une rafale de paquets.
        if (pacing.size() > 3) return false; // retard : l'image est sautée, le son passe
        pacing.add(parts);
        if (pacer == null) {
            pacer = new Thread(this::pace, "mcphone-direct-video");
            pacer.setDaemon(true);
            pacer.start();
        }
        return true;
    }

    private final java.util.concurrent.LinkedBlockingQueue<java.util.List<byte[]>> pacing = new java.util.concurrent.LinkedBlockingQueue<>();
    private Thread pacer;

    private void pace() {
        try {
            while (!closed) {
                java.util.List<byte[]> parts = pacing.poll(1, java.util.concurrent.TimeUnit.SECONDS);
                if (parts == null) continue;
                for (int i = 0; i < parts.size(); i++) {
                    raw(parts.get(i), remote);
                    if (i % 3 == 2) java.util.concurrent.locks.LockSupport.parkNanos(600_000); // ~5 Mbit/s en pointe
                }
            }
        } catch (InterruptedException ignored) { }
    }

    public void close() {
        closed = true;
        socket.close();
    }

    // ---- Boucle ---------------------------------------------------------------------------------------

    private void run(java.util.function.Consumer<List<String>> onCandidates) {
        List<String> mine = new ArrayList<>();
        try {
            for (InetAddress a : localAddresses()) mine.add(a.getHostAddress() + ":" + socket.getLocalPort());
        } catch (Exception ignored) { }
        // Tests à deux clients sur la même machine (le cloud bloque l'UDP vers Internet) : adresse locale en plus.
        if (Boolean.getBoolean("mcphone.p2p.loopback") || System.getenv("MCPHONE_P2P_LOOPBACK") != null || System.getenv("MCPHONE_DIRECT_LOOPBACK") != null) mine.add("127.0.0.1:" + socket.getLocalPort());
        String pub = stun();
        if (pub != null) mine.add(0, pub);
        onCandidates.accept(mine);

        byte[] buf = new byte[2048];
        long lastPunch = 0, start = System.currentTimeMillis();
        while (!closed) {
            long now = System.currentTimeMillis();
            // Perçage du NAT puis maintien de la liaison.
            if (now - lastPunch > (remote == null ? 150 : 400) && now - start < 120_000 || now - lastPunch > (remote != null ? 400 : 2000)) {
                lastPunch = now;
                byte[] hello = {0};
                if (remote != null) raw(hello, remote);
                else synchronized (candidates) { for (InetSocketAddress c : candidates) raw(hello, c); }
            }
            try {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                socket.receive(p);
                byte[] plain = decrypt(p.getData(), p.getLength());
                if (plain == null || plain.length == 0) continue;
                InetSocketAddress from = (InetSocketAddress) p.getSocketAddress();
                if (remote == null || !remote.equals(from)) {
                    remote = from;
                    PhoneMod.LOG.info("Appel : liaison directe établie");
                }
                lastHeard = System.currentTimeMillis();
                if (plain[0] != 0 && plain.length >= 5) receive(ByteBuffer.wrap(plain));
            } catch (SocketTimeoutException ignored) {
            } catch (Exception e) {
                if (!closed) PhoneMod.LOG.debug("Liaison directe", e);
            }
        }
    }

    private void receive(ByteBuffer b) {
        byte type = b.get();
        int id = b.getShort() & 0xFFFF, idx = b.get() & 0xFF, count = b.get() & 0xFF;
        byte[] part = new byte[b.remaining()];
        b.get(part);
        if (count <= 1) { onPacket.accept(type, ByteBuffer.wrap(part)); return; }
        byte[][] parts = partial.computeIfAbsent(id, k -> new byte[count][]);
        if (parts.length != count || idx >= count) return;
        parts[idx] = part;
        for (byte[] x : parts) if (x == null) return;
        partial.remove(id);
        if (partial.size() > 8) partial.clear(); // images incomplètes abandonnées
        int len = 0;
        for (byte[] x : parts) len += x.length;
        ByteBuffer all = ByteBuffer.allocate(len);
        for (byte[] x : parts) all.put(x);
        all.flip();
        onPacket.accept(type, all);
    }

    // ---- Chiffrement ------------------------------------------------------------------------------------

    private void raw(byte[] plain, InetSocketAddress to) {
        try {
            byte[] iv = new byte[12];
            RNG.nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
            byte[] enc = c.doFinal(plain);
            byte[] out = new byte[12 + enc.length];
            System.arraycopy(iv, 0, out, 0, 12);
            System.arraycopy(enc, 0, out, 12, enc.length);
            socket.send(new DatagramPacket(out, out.length, to));
        } catch (Exception ignored) { }
    }

    private byte[] decrypt(byte[] data, int len) {
        if (len < 12 + 16) return null;
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, data, 0, 12));
            return c.doFinal(data, 12, len - 12);
        } catch (Exception e) {
            return null; // paquet étranger ou altéré
        }
    }

    // ---- STUN / adresses ----------------------------------------------------------------------------------

    /** Adresse publique (ip:port) vue par un serveur STUN, ou null. */
    private String stun() {
        for (String[] s : STUN) {
            try {
                InetSocketAddress server = new InetSocketAddress(InetAddress.getByName(s[0]), Integer.parseInt(s[1]));
                byte[] req = new byte[20];
                ByteBuffer.wrap(req).putShort((short) 0x0001).putShort((short) 0).putInt(0x2112A442);
                byte[] tx = new byte[12];
                RNG.nextBytes(tx);
                System.arraycopy(tx, 0, req, 8, 12);
                for (int attempt = 0; attempt < 3; attempt++) {
                    socket.send(new DatagramPacket(req, req.length, server));
                    long until = System.currentTimeMillis() + 700;
                    while (System.currentTimeMillis() < until) {
                        byte[] buf = new byte[512];
                        DatagramPacket p = new DatagramPacket(buf, buf.length);
                        try { socket.receive(p); } catch (SocketTimeoutException e) { continue; }
                        String r = parseStun(buf, p.getLength(), tx);
                        if (r != null) return r;
                    }
                }
            } catch (Exception ignored) { }
        }
        return null;
    }

    private static String parseStun(byte[] buf, int len, byte[] tx) {
        if (len < 20) return null;
        ByteBuffer b = ByteBuffer.wrap(buf, 0, len);
        if (b.getShort() != 0x0101) return null;
        int msgLen = b.getShort() & 0xFFFF;
        if (b.getInt() != 0x2112A442) return null;
        for (int i = 0; i < 12; i++) if (b.get() != tx[i]) return null;
        int end = Math.min(len, 20 + msgLen);
        while (b.position() + 4 <= end) {
            int type = b.getShort() & 0xFFFF, alen = b.getShort() & 0xFFFF;
            int next = b.position() + ((alen + 3) & ~3);
            if ((type == 0x0020 || type == 0x0001) && alen >= 8) {
                b.get();
                int family = b.get();
                int port = b.getShort() & 0xFFFF;
                if (family == 1) {
                    byte[] ip = new byte[4];
                    b.get(ip);
                    if (type == 0x0020) {
                        port ^= 0x2112;
                        byte[] m = {0x21, 0x12, (byte) 0xA4, 0x42};
                        for (int k = 0; k < 4; k++) ip[k] ^= m[k];
                    }
                    return (ip[0] & 0xFF) + "." + (ip[1] & 0xFF) + "." + (ip[2] & 0xFF) + "." + (ip[3] & 0xFF) + ":" + port;
                }
            }
            if (next > end) break;
            b.position(next);
        }
        return null;
    }

    private static List<InetAddress> localAddresses() throws Exception {
        List<InetAddress> out = new ArrayList<>();
        for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            if (!ni.isUp() || ni.isLoopback() || ni.isVirtual()) continue;
            for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                if (a instanceof Inet4Address && a.isSiteLocalAddress()) out.add(a);
            }
        }
        return out;
    }

    private static byte[] hex(String s) {
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        return b;
    }
}
