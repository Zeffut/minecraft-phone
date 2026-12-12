package fr.zeffut.mcphone.client.net;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import fr.zeffut.mcphone.client.PhoneState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * « Téléphone sorti » partagé entre joueurs du même serveur, via le relais : chacun annonce son état,
 * et voit en troisième personne le téléphone des autres joueurs qui ont le mod.
 * Le serveur est désigné par un condensé de son adresse (l'adresse elle-même n'est jamais envoyée).
 * Thread de rendu / client uniquement.
 */
public final class Presence {
    /** Joueurs (uuid sans tirets) dont le téléphone est sorti, d'après le relais. */
    private static final Set<String> remote = new HashSet<>();
    /** Animation de sortie par joueur (0 = rangé, 1 = en main). */
    private static final Map<UUID, Anim> anim = new HashMap<>();

    private static final class Anim { float value; long last = System.nanoTime(); }

    private static boolean sent;
    private static String sentServer;
    private static boolean sentPhone;

    private Presence() {}

    /** Tick client : annonce l'état au relais quand il change. */
    public static void tick(Minecraft mc) {
        if (!PhoneNet.online()) {
            sent = false;
            remote.clear();
            return;
        }
        String server = mc.player == null ? null : serverKey(mc);
        boolean phone = server != null && PhoneState.isOpen() && fr.zeffut.mcphone.client.data.PhoneData.get().settings.showToOthers;
        if (sent && Objects.equals(server, sentServer) && phone == sentPhone) return;
        if (!Objects.equals(server, sentServer)) remote.clear();
        sent = true;
        sentServer = server;
        sentPhone = phone;
        Map<String, Object> m = new HashMap<>();
        m.put("t", "presence");
        m.put("server", server);
        m.put("phone", phone);
        PhoneNet.send(m);
    }

    /** Messages du relais. */
    public static void handle(String t, JsonObject m) {
        switch (t) {
            case "auth_ok" -> { sent = false; remote.clear(); }
            case "phones" -> {
                remote.clear();
                for (JsonElement e : m.getAsJsonArray("uuids")) remote.add(e.getAsString());
            }
            case "phone" -> {
                String id = m.get("uuid").getAsString();
                if (m.get("on").getAsBoolean()) remote.add(id); else remote.remove(id);
            }
            default -> { }
        }
    }

    /** Le joueur a-t-il son téléphone sorti ? */
    public static boolean phoneOut(UUID player) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null && mc.player.getUUID().equals(player)) return PhoneState.isOpen();
        return remote.contains(player.toString().replace("-", ""));
    }

    /** Progression lissée de l'animation de sortie (0..1), en temps réel. */
    public static float amount(UUID player) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null && mc.player.getUUID().equals(player)) return PhoneState.progress();
        boolean out = phoneOut(player);
        Anim a = anim.get(player);
        if (a == null) {
            if (!out) return 0f;
            a = new Anim();
            anim.put(player, a);
        }
        long now = System.nanoTime();
        float dt = Math.min(0.1f, (now - a.last) / 1e9f);
        a.last = now;
        a.value = out ? Math.min(1f, a.value + dt / PhoneState.OPEN_SECONDS) : Math.max(0f, a.value - dt / PhoneState.CLOSE_SECONDS);
        if (!out && a.value <= 0f) anim.remove(player);
        return a.value;
    }

    private static String cachedIp, cachedKey;

    /** Condensé de l'adresse du serveur multijoueur ; null en solo (personne d'autre à prévenir). */
    static String serverKey(Minecraft mc) {
        ServerData sd = mc.getCurrentServer();
        if (sd == null || sd.ip == null) return null;
        String ip = sd.ip.trim().toLowerCase(Locale.ROOT);
        if (ip.equals(cachedIp)) return cachedKey;
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(("mcphone|" + ip).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 16; i++) sb.append(String.format("%02x", h[i]));
            cachedIp = ip;
            cachedKey = sb.toString();
            return cachedKey;
        } catch (Exception e) {
            return null;
        }
    }
}
