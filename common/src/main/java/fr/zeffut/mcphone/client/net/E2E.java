package fr.zeffut.mcphone.client.net;

import fr.zeffut.mcphone.PhoneMod;
import net.minecraft.client.Minecraft;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Chiffrement de bout en bout entre amis (messagerie pair-à-pair, 0.14).
 * <p>
 * Chaque compte a une paire de clés X25519 gardée sur le PC ({@code config/mcphone/keys/<uuid>.key}) ; la clé publique est
 * annoncée au relais, qui la donne aux amis. Deux amis calculent le même secret (ECDH X25519), d'où l'on dérive (HKDF-SHA256)
 * la clé des copies gardées par le relais (AES-256-GCM, illisibles par lui), celle du tunnel de secours et, par session,
 * celle de la liaison directe UDP. Limite connue : pas de vérification des clés entre joueurs (le relais pourrait en
 * substituer une) ; c'est la confiance « au premier usage » d'un service de messagerie sans numéro de sécurité.
 */
public final class E2E {
    private static final byte[] X25519_PREFIX = HexFormat.of().parseHex("302a300506032b656e032100");
    private static final SecureRandom RNG = new SecureRandom();
    private static KeyPair pair;
    private static String owner;
    private static final Map<String, byte[]> SECRETS = new ConcurrentHashMap<>();

    private E2E() {}

    /** Charge (ou crée) la paire de clés du compte. */
    public static synchronized void load(String uuid) {
        if (uuid.equals(owner) && pair != null) return;
        owner = uuid;
        SECRETS.clear();
        Path f = Minecraft.getInstance().gameDirectory.toPath().resolve("config").resolve("mcphone").resolve("keys").resolve(uuid + ".key");
        try {
            if (Files.exists(f)) {
                String[] parts = Files.readString(f).trim().split(":");
                KeyFactory kf = KeyFactory.getInstance("XDH");
                PrivateKey priv = kf.generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(parts[0])));
                PublicKey pub = kf.generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(parts[1])));
                pair = new KeyPair(pub, priv);
                return;
            }
        } catch (Exception e) {
            PhoneMod.LOG.warn("Clé de messagerie illisible, nouvelle clé", e);
        }
        try {
            pair = KeyPairGenerator.getInstance("X25519").generateKeyPair();
            Files.createDirectories(f.getParent());
            Files.writeString(f, Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded()) + ":"
                    + Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()));
        } catch (Exception e) {
            PhoneMod.LOG.warn("Clé de messagerie impossible à créer", e);
            pair = null;
        }
    }

    public static boolean ready() { return pair != null; }

    /** Clé publique brute (32 octets) en base64, ou null. */
    public static String publicKey() {
        if (pair == null) return null;
        byte[] enc = pair.getPublic().getEncoded();
        return Base64.getEncoder().encodeToString(Arrays.copyOfRange(enc, enc.length - 32, enc.length));
    }

    /** Secret partagé avec un ami (clé publique en base64), mis en cache. */
    private static byte[] secret(String peerPk) throws Exception {
        byte[] s = SECRETS.get(peerPk);
        if (s != null) return s;
        byte[] raw = Base64.getDecoder().decode(peerPk);
        if (raw.length != 32) throw new IllegalArgumentException("clé publique invalide");
        byte[] spki = new byte[X25519_PREFIX.length + 32];
        System.arraycopy(X25519_PREFIX, 0, spki, 0, X25519_PREFIX.length);
        System.arraycopy(raw, 0, spki, X25519_PREFIX.length, 32);
        PublicKey pub = KeyFactory.getInstance("XDH").generatePublic(new X509EncodedKeySpec(spki));
        KeyAgreement ka = KeyAgreement.getInstance("XDH");
        ka.init(pair.getPrivate());
        ka.doPhase(pub, true);
        s = ka.generateSecret();
        SECRETS.put(peerPk, s);
        return s;
    }

    /** HKDF-SHA256 (extraction puis une expansion), sel fixe, contexte {@code info}. */
    static byte[] derive(String peerPk, String info, int len) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("mcphone-e2e-v1".getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] prk = mac.doFinal(secret(peerPk));
        mac.init(new SecretKeySpec(prk, "HmacSHA256"));
        mac.update(info.getBytes(StandardCharsets.UTF_8));
        mac.update((byte) 1);
        return Arrays.copyOf(mac.doFinal(), len);
    }

    /** Clé (hex, 16 octets) d'une liaison directe pour la session {@code sid}. */
    public static String linkKey(String peerPk, String sid) {
        try { return HexFormat.of().formatHex(derive(peerPk, "link|" + sid, 16)); } catch (Exception e) { return null; }
    }

    /** Chiffre pour un ami : base64(iv | texte chiffré + étiquette). {@code aad} lie le message à l'expéditeur et au destinataire. */
    public static String seal(String peerPk, String purpose, byte[] plain, String aad) {
        try {
            byte[] iv = new byte[12];
            RNG.nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(derive(peerPk, purpose, 32), "AES"), new GCMParameterSpec(128, iv));
            c.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
            byte[] enc = c.doFinal(plain);
            byte[] out = new byte[12 + enc.length];
            System.arraycopy(iv, 0, out, 0, 12);
            System.arraycopy(enc, 0, out, 12, enc.length);
            return Base64.getEncoder().encodeToString(out);
        } catch (Exception e) {
            PhoneMod.LOG.debug("Chiffrement impossible", e);
            return null;
        }
    }

    /** Déchiffre (null si altéré, mauvaise clé ou mauvais destinataire). */
    public static byte[] open(String peerPk, String purpose, String b64, String aad) {
        try {
            byte[] all = Base64.getDecoder().decode(b64);
            if (all.length < 12 + 16) return null;
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(derive(peerPk, purpose, 32), "AES"), new GCMParameterSpec(128, all, 0, 12));
            c.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
            return c.doFinal(all, 12, all.length - 12);
        } catch (Exception e) {
            return null;
        }
    }

    public static String randomHex(int bytes) {
        byte[] b = new byte[bytes];
        RNG.nextBytes(b);
        return HexFormat.of().formatHex(b);
    }
}
