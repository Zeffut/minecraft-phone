package fr.zeffut.mcphone.client.music;

import static fr.zeffut.mcphone.client.ui.I18n.N_;
import static fr.zeffut.mcphone.client.ui.I18n.tr;
import static fr.zeffut.mcphone.client.ui.I18n.trn;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import fr.zeffut.mcphone.PhoneMod;
import fr.zeffut.mcphone.client.net.Online;
import fr.zeffut.mcphone.client.net.PhoneNet;
import fr.zeffut.mcphone.client.ui.PhoneOS;
import net.minecraft.client.Minecraft;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Écoute en groupe : l'hôte diffuse ce qu'il écoute (disque, son perso ou musique du PC), les invités le suivent,
 * calés sur l'horloge du relais. Les sons perso sont envoyés une fois (par morceaux) puis gardés en cache.
 */
public final class Party {
    private static final Party INSTANCE = new Party();
    private static final int CHUNK = 192 * 1024;
    public static final long MAX_SHARE = 25L * 1024 * 1024;

    public static Party get() { return INSTANCE; }

    public record Member(String uuid, String name, String number, String state) {}

    public record Invite(String id, Online.Person from, Online.Person host, String title, long at) {}

    public record Reaction(String glyph, String name, long at, double x) {}

    // Soirée en cours
    private String id;
    private String hostUuid;
    private final List<Member> members = new ArrayList<>();
    /** Dernier état reçu de l'hôte (invité). */
    private JsonObject remote;
    private long remoteAt;
    private BufferedImage remoteCover;
    private final List<Invite> invites = new ArrayList<>();
    public final List<Reaction> reactions = new ArrayList<>();
    private boolean creating;

    // Horloge du relais
    private long clockOffset;
    private long bestRtt = Long.MAX_VALUE;

    // Hôte : diffusion
    private String sentKey = "";
    private long sentAt;
    private boolean sentPlaying;
    private double sentPos;
    private String sentCoverKey = "";
    private final Set<String> hashing = ConcurrentHashMap.newKeySet();
    private final Map<String, Track> bySha = new ConcurrentHashMap<>();

    // Invité : téléchargement
    private String dlSha, dlExt;
    private byte[][] dlParts;
    private int dlGot;
    private long dlAskedAt;
    private String dlError;
    private Track shared;

    private Party() {}

    /** Champ texte d'un message JSON ("" s'il manque). */
    public static String str(JsonObject o, String k) {
        return o != null && o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsString() : "";
    }

    public boolean active() { return id != null; }

    public boolean isHost() { return id != null && Online.get().me != null && Online.get().me.uuid().equals(hostUuid); }

    public boolean isListener() { return id != null && !isHost(); }

    public boolean creating() { return creating; }

    public List<Member> members() { return members; }

    public List<Invite> invites() { return invites; }

    public JsonObject remote() { return remote; }

    public BufferedImage remoteCover() { return remoteCover; }

    public Member host() {
        for (Member m : members) if (m.uuid.equals(hostUuid)) return m;
        return null;
    }

    public int listeners() {
        int n = 0;
        for (Member m : members) if (m.state.equals("in") && !m.uuid.equals(hostUuid)) n++;
        return n;
    }

    /** Progression du téléchargement du son de l'hôte (0..1), ou -1. */
    public double download() { return dlSha == null || dlParts == null ? (dlSha != null ? 0 : -1) : dlGot / (double) dlParts.length; }

    public String downloadError() { return dlError; }

    /** Ce qu'un invité dit de sa lecture (pour l'hôte) : code play / dl / err / mute / noout / wait, avec un pourcentage. */
    public record ListenerStatus(String code, int pct, long at) {}

    private final Map<String, ListenerStatus> statuses = new java.util.concurrent.ConcurrentHashMap<>();
    private String sentStatus = "";
    private long sentStatusAt;

    /** État de lecture récent d'un invité (null si inconnu ou trop ancien, par exemple un invité en ancienne version). */
    public ListenerStatus statusOf(String uuid) {
        ListenerStatus st = statuses.get(uuid);
        return st == null || System.currentTimeMillis() - st.at > 25000 ? null : st;
    }

    /** Invité : dit à l'hôte s'il entend vraiment quelque chose (sinon pourquoi). */
    private void sendStatus() {
        String kind = remoteKind();
        String code;
        int pct = 0;
        boolean pc = kind.equals("pc");
        if (kind.equals("none")) code = "wait";
        else if (pc && !PcStream.receiving()) code = "wait";
        else if (!pc && dlError != null) code = "err";
        else if (!pc && dlSha != null) { code = "dl"; pct = (int) Math.round(Math.max(0, download()) * 100); }
        else if (!pc && (Player.get().track() == null || Player.get().loading())) code = "wait";
        else if (pc ? PcStream.noOutput : Player.noOutput) code = "noout";
        else if (Player.volume() <= 0.001f) code = "mute";
        else code = "play";
        String key = code + pct / 10;
        long now = System.currentTimeMillis();
        if (key.equals(sentStatus) && now - sentStatusAt < 10000) return;
        sentStatus = key;
        sentStatusAt = now;
        JsonObject st = new JsonObject();
        st.addProperty("c", code);
        st.addProperty("p", pct);
        JsonObject msg = new JsonObject();
        msg.addProperty("t", "party_status");
        msg.add("st", st);
        PhoneNet.send(msg);
    }

    public long serverNow() { return System.currentTimeMillis() + clockOffset; }

    // ---- Actions ---------------------------------------------------------------------------------

    public void create() {
        if (!PhoneNet.online()) return;
        creating = true;
        PhoneNet.send(Map.of("t", "party_new"));
        syncClock();
    }

    public void invite(String number) { PhoneNet.send(Map.of("t", "party_invite", "to", number)); }

    public void join(Invite inv) {
        invites.remove(inv);
        PhoneNet.send(Map.of("t", "party_join", "id", inv.id));
        syncClock();
    }

    public void decline(Invite inv) {
        invites.remove(inv);
        PhoneNet.send(Map.of("t", "party_decline", "id", inv.id));
    }

    public void leave() {
        if (id == null) return;
        PhoneNet.send(Map.of("t", "party_leave"));
        boolean listener = isListener();
        reset();
        if (listener) Player.get().stop();
    }

    public void react(String glyph) {
        if (id == null) return;
        PhoneNet.send(Map.of("t", "party_react", "e", glyph));
        addReaction(glyph, tr("Moi"));
    }

    private void addReaction(String glyph, String name) {
        reactions.add(new Reaction(glyph, name, System.currentTimeMillis(), 0.2 + Math.random() * 0.6));
        while (reactions.size() > 20) reactions.remove(0);
    }

    private void syncClock() {
        bestRtt = Long.MAX_VALUE;
        for (int i = 0; i < 4; i++) PhoneNet.send(Map.of("t", "party_clock", "c", System.currentTimeMillis()));
    }

    private void reset() {
        id = null;
        hostUuid = null;
        members.clear();
        statuses.clear();
        sentStatus = "";
        remote = null;
        remoteCover = null;
        sentKey = "";
        sentCoverKey = "";
        dlSha = null;
        dlParts = null;
        dlError = null;
        shared = null;
        creating = false;
        PcStream.listen(false);
        PcStream.stopCapture();
    }

    // ---- Messages du relais -----------------------------------------------------------------------

    /** Renvoie true si le message concernait l'écoute en groupe. */
    public boolean handle(String t, JsonObject m) {
        if (!t.startsWith("party")) return false;
        switch (t) {
            case "party" -> {
                String pid = Party.str(m, "id");
                boolean fresh = !pid.equals(id);
                id = pid;
                hostUuid = Party.str(m, "host");
                creating = false;
                List<Member> old = new ArrayList<>(members);
                members.clear();
                for (JsonElement e : m.getAsJsonArray("members")) {
                    JsonObject o = e.getAsJsonObject();
                    members.add(new Member(Party.str(o, "uuid"), Party.str(o, "name"), Party.str(o, "number"), Party.str(o, "state")));
                }
                if (fresh) { sentKey = ""; sentCoverKey = ""; }
                if (isHost()) {
                    for (Member mb : members) {
                        boolean was = old.stream().anyMatch(o -> o.uuid.equals(mb.uuid) && o.state.equals("in"));
                        if (mb.state.equals("in") && !was && !mb.uuid.equals(hostUuid)) sentKey = ""; // renvoie l'état
                    }
                }
            }
            case "party_end" -> {
                boolean listener = isListener();
                String reason = Party.str(m, "reason");
                reset();
                if (listener) Player.get().stop();
                if (!reason.isEmpty()) PhoneOS.get().notify("music", tr("Écoute terminée"), fr.zeffut.mcphone.client.ui.I18n.trMsg(reason));
            }
            case "party_invite" -> {
                Online o = Online.get();
                Online.Person from = o.personOf(m.getAsJsonObject("peer"));
                Online.Person host = m.get("host").isJsonObject() ? o.personOf(m.getAsJsonObject("host")) : from;
                String pid = Party.str(m, "id");
                invites.removeIf(i -> i.id.equals(pid));
                invites.add(0, new Invite(pid, from, host, Party.str(m, "title"), System.currentTimeMillis()));
                PhoneOS.get().notify("music", from.name(), tr("t'invite à écouter de la musique ensemble") + " 🎧");
            }
            case "party_uninvite" -> { String pid = Party.str(m, "id"); invites.removeIf(i -> i.id.equals(pid)); }
            case "party_joined" -> {
                String name = Party.str(m, "name");
                if (!name.isEmpty()) PhoneOS.get().toast(tr("%s écoute avec toi", name));
            }
            case "party_sync" -> {
                if (!Party.str(m, "id").equals(id) || isHost()) return true;
                remote = m.getAsJsonObject("s");
                remoteAt = System.currentTimeMillis();
                applyRemote();
            }
            case "party_cover" -> {
                if (!Party.str(m, "id").equals(id)) return true;
                remoteCover = null;
                if (m.has("data") && !m.get("data").isJsonNull()) {
                    try { remoteCover = Tags.image(Base64.getDecoder().decode(m.get("data").getAsString())); } catch (Exception ignored) { }
                }
            }
            case "party_need" -> { if (isHost()) sendFile(Party.str(m, "sha"), Party.str(m, "from")); }
            case "party_file" -> onChunk(m);
            case "party_status" -> {
                if (!isHost() || !m.has("st") || !m.get("st").isJsonObject()) return true;
                JsonObject st = m.getAsJsonObject("st");
                int pct = st.has("p") ? Math.max(0, Math.min(100, st.get("p").getAsInt())) : 0;
                statuses.put(Party.str(m, "from"), new ListenerStatus(Party.str(st, "c"), pct, System.currentTimeMillis()));
            }
            case "party_react" -> addReaction(Party.str(m, "e"), Party.str(m, "name"));
            case "party_clock" -> {
                long c = m.get("c").getAsLong(), s = m.get("s").getAsLong(), now = System.currentTimeMillis();
                long rtt = now - c;
                if (rtt >= 0 && rtt < bestRtt) {
                    bestRtt = rtt;
                    clockOffset = s + rtt / 2 - now;
                }
            }
            default -> { }
        }
        return true;
    }

    // ---- Hôte : ce que j'écoute -------------------------------------------------------------------

    /** Appelé à chaque tick : diffuse l'état de lecture de l'hôte quand il change (et régulièrement). */
    public void tick() {
        if (id != null && !PhoneNet.online()) { reset(); return; }
        invites.removeIf(i -> System.currentTimeMillis() - i.at > 5 * 60_000);
        reactions.removeIf(r -> System.currentTimeMillis() - r.at > 3000);
        if (id == null) return;
        if (isHost()) hostTick();
        else listenerTick();
    }

    private void hostTick() {
        PcStream.host(MusicSource.current() == MusicSource.PC && PcMedia.get().state() != null && listeners() > 0);
        JsonObject s = new JsonObject();
        Player pl = Player.get();
        Track t = pl.track();
        PcMedia.State pc = PcMedia.get().state();
        boolean usePc = MusicSource.current() == MusicSource.PC && pc != null;
        String coverKey;
        BufferedImage coverImg = null;
        byte[] coverBytes = null;
        if (usePc) {
            PcMedia.get().touch();
            s.addProperty("kind", "pc");
            s.addProperty("id", pc.key());
            s.addProperty("title", pc.title());
            s.addProperty("artist", pc.artist());
            s.addProperty("album", pc.album() == null ? "" : pc.album());
            s.addProperty("app", pc.appName());
            s.addProperty("dur", pc.dur());
            s.addProperty("playing", pc.playing());
            s.addProperty("pos", pc.position());
            // Le son lui-même est diffusé en direct (sauf Mac ou capture impossible).
            s.addProperty("stream", PcStream.supported() && PcStream.captureProblem() == null);
            coverKey = "pc:" + pc.key() + ":" + (PcMedia.get().coverBytes() == null ? 0 : PcMedia.get().coverBytes().length);
            coverBytes = PcMedia.get().coverBytes();
        } else if (t != null) {
            String sid;
            if (t.kind == Track.Kind.DISC) {
                s.addProperty("kind", "disc");
                sid = t.id;
            } else {
                // Son perso : on a besoin de son empreinte (calculée en tâche de fond).
                if (t.sha1 == null) {
                    if (hashing.add(t.key())) Library.IO.execute(() -> {
                        try { bySha.put(Library.sha1(t), t); } catch (Exception e) { PhoneMod.LOG.warn("Empreinte impossible", e); }
                        hashing.remove(t.key());
                    });
                    return;
                }
                bySha.put(t.sha1, t);
                s.addProperty("kind", "file");
                sid = t.sha1;
                s.addProperty("ext", Decoder.ext(t.file.getFileName().toString()));
                try { s.addProperty("size", Files.size(t.file)); } catch (Exception ignored) { }
            }
            s.addProperty("id", sid);
            s.addProperty("title", t.title);
            s.addProperty("artist", t.artist);
            s.addProperty("album", t.album == null ? "" : t.album);
            s.addProperty("dur", pl.duration());
            s.addProperty("playing", pl.playing() && !pl.loading());
            s.addProperty("pos", pl.position());
            coverKey = "t:" + t.key() + ":" + (t.coverBytes == null ? 0 : 1);
            coverBytes = t.coverBytes;
            if (coverBytes == null && t.kind == Track.Kind.DISC) coverImg = Covers.discCover(t, 240);
        } else {
            s.addProperty("kind", "none");
            s.addProperty("playing", false);
            s.addProperty("pos", 0);
            coverKey = "none";
        }
        s.addProperty("at", serverNow());
        String key = s.get("kind").getAsString() + "|" + (s.has("id") ? s.get("id").getAsString() : "");
        boolean playing = s.get("playing").getAsBoolean();
        double pos = s.get("pos").getAsDouble();
        long now = System.currentTimeMillis();
        double expected = sentPlaying ? sentPos + (now - sentAt) / 1000.0 : sentPos;
        boolean changed = !key.equals(sentKey) || playing != sentPlaying || Math.abs(expected - pos) > 1.5;
        if (changed || now - sentAt > 8000) {
            sentKey = key;
            sentPlaying = playing;
            sentPos = pos;
            sentAt = now;
            JsonObject msg = new JsonObject();
            msg.addProperty("t", "party_set");
            msg.add("s", s);
            PhoneNet.send(msg);
        }
        if (!coverKey.equals(sentCoverKey)) {
            sentCoverKey = coverKey;
            final byte[] cb = coverBytes;
            final BufferedImage ci = coverImg;
            Library.IO.execute(() -> {
                String data = Covers.encodeForShare(cb, ci);
                JsonObject msg = new JsonObject();
                msg.addProperty("t", "party_cover");
                if (data != null) msg.addProperty("data", data);
                PhoneNet.send(msg);
            });
        }
    }

    /** Envoie un son perso à un invité qui ne l'a pas. */
    private void sendFile(String sha, String to) {
        Track t = bySha.get(sha);
        if (t == null || t.file == null) { PhoneMod.LOG.info("Écoute partagée : son demandé inconnu ({})", sha); return; }
        String pid = id;
        Library.IO.execute(() -> {
            try {
                long size = Files.size(t.file);
                if (size > MAX_SHARE) return;
                byte[] all = Files.readAllBytes(t.file);
                int n = (int) ((all.length + CHUNK - 1) / CHUNK);
                PhoneMod.LOG.info("Écoute partagée : envoi du son ({} Ko, {} morceaux) à un invité", all.length / 1024, n);
                String ext = Decoder.ext(t.file.getFileName().toString());
                for (int i = 0; i < n && pid.equals(id); i++) {
                    int off = i * CHUNK, len = Math.min(CHUNK, all.length - off);
                    JsonObject msg = new JsonObject();
                    msg.addProperty("t", "party_file");
                    msg.addProperty("to", to);
                    msg.addProperty("sha", sha);
                    msg.addProperty("i", i);
                    msg.addProperty("n", n);
                    msg.addProperty("ext", ext);
                    msg.addProperty("data", Base64.getEncoder().encodeToString(Arrays.copyOfRange(all, off, off + len)));
                    PhoneNet.send(msg);
                    Thread.sleep(40);
                }
            } catch (Exception e) {
                PhoneMod.LOG.warn("Envoi du son impossible", e);
            }
        });
    }

    // ---- Invité : suivre l'hôte -------------------------------------------------------------------

    /** Position actuelle de l'hôte (secondes), d'après le dernier état reçu. */
    public double remotePosition() {
        if (remote == null) return 0;
        double pos = remote.get("pos").getAsDouble();
        if (remote.get("playing").getAsBoolean()) {
            long at = remote.has("at") ? remote.get("at").getAsLong() : 0;
            pos += at > 0 ? (serverNow() - at) / 1000.0 : (System.currentTimeMillis() - remoteAt) / 1000.0;
        }
        double dur = remote.has("dur") ? remote.get("dur").getAsDouble() : 0;
        return dur > 0 ? Math.min(pos, dur) : Math.max(0, pos);
    }

    public String remoteKind() { return remote == null ? "none" : Party.str(remote, "kind"); }

    private Path cached(String sha, String ext) { return Library.cacheDir().resolve(sha + "." + ext); }

    /** Morceau correspondant à l'état de l'hôte, ou null s'il n'est pas (encore) disponible ici. */
    private Track remoteTrack() {
        String kind = remoteKind();
        String rid = Party.str(remote, "id");
        if (kind.equals("disc")) return Library.get().disc(rid);
        if (!kind.equals("file")) return null;
        if (shared != null && shared.id.equals(rid)) return shared;
        String ext = Party.str(remote, "ext");
        if (!ext.matches("[a-z0-9]{1,5}")) return null;
        Path p = cached(rid, ext);
        if (Files.isRegularFile(p)) {
            shared = new Track(Track.Kind.SHARED, rid, Party.str(remote, "title"), Party.str(remote, "artist"), Party.str(remote, "album"),
                    remote.get("dur").getAsDouble(), p, null, null);
            return shared;
        }
        // On demande le fichier à l'hôte (une fois, puis à nouveau si rien n'arrive).
        long size = remote.has("size") ? remote.get("size").getAsLong() : 0;
        if (size > MAX_SHARE) { dlError = N_("Fichier trop lourd pour être partagé"); return null; }
        // Rien reçu depuis 20 s (ou un transfert interrompu depuis 15 s) : on redemande ; les morceaux déjà reçus sont gardés.
        boolean stalled = rid.equals(dlSha) && (dlGot == 0 ? System.currentTimeMillis() - dlAskedAt > 20000 : System.currentTimeMillis() - dlAskedAt > 15000);
        if (stalled && dlGot > 0) {
            PhoneMod.LOG.info("Écoute partagée : transfert interrompu ({} morceaux reçus), nouvelle demande", dlGot);
            dlAskedAt = System.currentTimeMillis();
            PhoneNet.send(Map.of("t", "party_need", "sha", rid));
        } else if (!rid.equals(dlSha) || stalled) {
            PhoneMod.LOG.info("Écoute partagée : demande du son {} à l'hôte", rid.substring(0, Math.min(8, rid.length())));
            dlSha = rid;
            dlExt = ext;
            dlParts = null;
            dlGot = 0;
            dlError = null;
            dlAskedAt = System.currentTimeMillis();
            PhoneNet.send(Map.of("t", "party_need", "sha", rid));
        }
        return null;
    }

    private void onChunk(JsonObject m) {
        String sha = Party.str(m, "sha");
        if (!sha.equals(dlSha)) return;
        int i = m.get("i").getAsInt(), n = m.get("n").getAsInt();
        if (dlParts == null || dlParts.length != n) { dlParts = new byte[n][]; dlGot = 0; }
        if (i < 0 || i >= n || dlParts[i] != null) return;
        dlParts[i] = Base64.getDecoder().decode(m.get("data").getAsString());
        dlGot++;
        dlAskedAt = System.currentTimeMillis();
        if (dlGot < n) return;
        PhoneMod.LOG.info("Écoute partagée : son reçu ({} morceaux)", n);
        byte[][] parts = dlParts;
        String ext = dlExt;
        Library.IO.execute(() -> {
            try {
                Path dir = Library.cacheDir();
                Files.createDirectories(dir);
                Path tmp = dir.resolve(sha + ".part");
                try (var out = Files.newOutputStream(tmp)) { for (byte[] b : parts) out.write(b); }
                if (!Library.sha1(tmp).equals(sha)) { Files.deleteIfExists(tmp); throw new IllegalStateException("fichier corrompu"); }
                Files.move(tmp, cached(sha, ext), StandardCopyOption.REPLACE_EXISTING);
                trimCache(dir);
                Minecraft.getInstance().execute(() -> { if (sha.equals(dlSha)) { dlSha = null; dlParts = null; applyRemote(); } });
            } catch (Exception e) {
                PhoneMod.LOG.warn("Réception du son impossible", e);
                Minecraft.getInstance().execute(() -> { dlError = N_("Réception du son impossible"); dlSha = null; dlParts = null; });
            }
        });
    }

    /** Garde le cache des sons reçus sous 300 Mo (les plus anciens partent). */
    private static void trimCache(Path dir) {
        try (var s = Files.list(dir)) {
            List<Path> files = new ArrayList<>(s.filter(Files::isRegularFile).toList());
            files.sort(Comparator.comparingLong(p -> p.toFile().lastModified()));
            long total = 0;
            for (Path p : files) total += p.toFile().length();
            for (Path p : files) {
                if (total < 300L * 1024 * 1024) break;
                total -= p.toFile().length();
                Files.deleteIfExists(p);
            }
        } catch (Exception ignored) { }
    }

    private void listenerTick() {
        if (remote == null) return;
        // Recalage régulier sur l'hôte.
        if (Minecraft.getInstance().level != null && (System.currentTimeMillis() / 50) % 10 == 0) applyRemote();
        if (Minecraft.getInstance().level != null && (System.currentTimeMillis() / 50) % 20 == 5) sendStatus();
    }

    private void applyRemote() {
        if (remote == null || !isListener()) return;
        String kind = remoteKind();
        Player pl = Player.get();
        PcStream.listen(kind.equals("pc"));
        if (kind.equals("pc") || kind.equals("none")) {
            if (pl.track() != null) pl.stop();
            return;
        }
        Track t = remoteTrack();
        if (t == null) { if (pl.track() != null) pl.stop(); return; }
        boolean playing = remote.get("playing").getAsBoolean();
        double target = remotePosition();
        if (!t.sameAs(pl.track())) {
            pl.play(t, target + (playing ? 0.15 : 0), playing);
            return;
        }
        if (pl.loading()) return;
        if (playing && pl.paused()) { pl.seek(target); pl.resume(); }
        else if (!playing && pl.playing()) pl.pause();
        if (Math.abs(pl.position() - target) > 0.35) pl.seek(target + (playing ? 0.05 : 0));
    }
}
