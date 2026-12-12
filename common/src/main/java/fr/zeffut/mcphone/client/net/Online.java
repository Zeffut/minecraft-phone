package fr.zeffut.mcphone.client.net;

import static fr.zeffut.mcphone.client.ui.I18n.N_;
import static fr.zeffut.mcphone.client.ui.I18n.tr;
import static fr.zeffut.mcphone.client.ui.I18n.trn;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import fr.zeffut.mcphone.client.data.PhoneData;
import fr.zeffut.mcphone.client.ui.PhoneOS;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.*;

/** État en ligne (compte, contacts, SMS, publications, banque) tenu à jour par les messages du relais. Thread de rendu. */
public final class Online {
    private static final Online INSTANCE = new Online();

    public record Person(String uuid, String name, String number, boolean online) {}
    /**
     * Message. 0.13 : {@code media} = photo jointe (id sur le relais, négatif = envoi en cours), {@code grp} = groupe,
     * {@code gid} = id commun aux copies d'un message de groupe. {@code local} = numéro d'envoi tant que le relais n'a pas confirmé.
     * 0.14 : {@code mid} = identifiant pair-à-pair (commun à l'expéditeur et aux destinataires, 0 = message du relais) ;
     * {@code id} est alors un numéro local croissant (au-delà de {@link Chat#LOCAL_BASE}).
     */
    public record Msg(long id, String src, String dst, String body, long ts, long media, String grp, long gid, long local, long mid) {
        public boolean pending() { return id < 0; }
        /** Identifiant commun (réactions) : celui du groupe, sinon l'identifiant pair-à-pair, sinon celui du message. */
        public long canon() { return gid > 0 ? gid : mid != 0 ? mid : id; }
        public boolean isGroup() { return grp != null && !grp.isEmpty(); }
    }
    public record Group(String id, String name, List<String> members) {}
    public record Contact(String number, String name) {}
    public record Tx(long id, long amount, String memo, long ts, String srcName, String srcNumber, String dstName, String dstNumber, boolean incoming) {}
    /** Demande d'ami (reçue ou envoyée) ou joueur bloqué. Le numéro peut être vide s'il le réserve à ses amis. */
    public record Request(Person person, String note, long ts) {}

    public Person me;
    public long balance;
    public boolean dailyReady;
    public final Map<String, Person> people = new HashMap<>();
    public final List<Contact> contacts = new ArrayList<>();
    public final List<Msg> messages = new ArrayList<>();
    public final List<Tx> txs = new ArrayList<>();
    public boolean synced;
    public String lastError;
    public long lastErrorAt;
    /** Dernier résultat de recherche de numéro. */
    public Person lookup;
    public String lookupQuery;
    /** Ajout rapide : résultats de recherche par pseudo / numéro. */
    public final List<Person> searchResults = new ArrayList<>();
    public String searchQuery = "";
    /** Joueurs connectés au même serveur Minecraft (avec le mod). */
    public final List<Person> nearby = new ArrayList<>();
    public long nearbyAt;
    /** Fiches reçues (« AirDrop ») en attente d'ajout. */
    public final List<Person> shares = new ArrayList<>();

    // ---- Amis et confidentialité (message relais « social ») ----
    /** true dès que le relais gère les amis : {@link #contacts} = liste d'amis (surnom ou pseudo). */
    public boolean socialSeen;
    public final List<Person> friends = new ArrayList<>();
    public final List<Request> incoming = new ArrayList<>();
    public final List<Request> outgoing = new ArrayList<>();
    public final List<Request> blocked = new ArrayList<>();
    /** Réglages de confidentialité (tenus par le relais, synchronisés entre PC). */
    public final Map<String, Object> privacy = new HashMap<>();
    public boolean privacyLoaded;
    /** Dernier virement confirmé (pour l'animation de la Banque). */
    public JsonObject lastSent;
    public long lastSentAt;
    // ---- Messages enrichis (0.13) ----
    /** Fonctions annoncées par le relais (vide = ancien relais : ni photos ni groupes). */
    public final Set<String> features = new HashSet<>();
    public final Map<String, Group> groups = new LinkedHashMap<>();
    /** Réactions : id commun du message -> (numéro -> réaction). */
    public final Map<Long, LinkedHashMap<String, String>> reactions = new HashMap<>();
    /** Accusés de lecture : numéro du correspondant -> {lu jusqu'à l'id, heure}. */
    public final Map<String, long[]> reads = new HashMap<>();
    /** « En train d'écrire » : conversation -> (numéro -> fin d'affichage). */
    public final Map<String, Map<String, Long>> typing = new HashMap<>();
    /** Envois confirmés : id commun -> numéro d'envoi local (pour garder la même bulle à l'écran). */
    public final Map<Long, Long> confirmed = new HashMap<>();
    /** Messages envoyés pas encore confirmés par le relais. */
    public final List<Msg> pending = new ArrayList<>();
    /** Envois refusés par le relais (pas amis) : la bulle reste, en échec, avec « Ajouter en ami » (numéros d'envoi locaux). */
    public final Set<Long> failedLocal = new HashSet<>();
    /** 0.14 : clé publique des amis qui parlent la messagerie pair-à-pair (numéro -> clé). */
    public final Map<String, String> pks = new HashMap<>();
    /** Groupe créé à la demande : référence -> premier message à envoyer. */
    private final Map<String, Runnable> groupWaiters = new HashMap<>();
    /** Dernier groupe créé (pour ouvrir sa conversation). */
    public String lastMadeGroup;
    private long nextLocal = 1;

    private Online() {}

    public static Online get() { return INSTANCE; }

    void onDisconnected() { /* on garde les données affichées ; elles seront resynchronisées */ }

    // ---- Lecture ------------------------------------------------------------------------------------

    public static String format(String number) {
        if (number == null || number.length() != 10) return number == null ? "" : number;
        return number.substring(0, 2) + " " + number.substring(2, 4) + " " + number.substring(4, 6) + " " + number.substring(6, 8) + " " + number.substring(8);
    }

    public String contactName(String number) {
        for (Contact c : contacts) if (c.number.equals(number)) return c.name;
        return null;
    }

    /** Nom à afficher pour un numéro : contact > pseudo > numéro. */
    public String displayName(String number) {
        String c = contactName(number);
        if (c != null) return c;
        Person p = people.get(number);
        if (p != null) return p.name;
        return format(number);
    }

    // ---- Amis ----

    public boolean isFriendUuid(String uuid) {
        for (Person p : friends) if (p.uuid().equals(uuid)) return true;
        return false;
    }

    /** Ce numéro est-il un ami réciproque ? (avant la liste d'amis du relais : un contact) */
    public boolean isFriendNumber(String number) {
        if (!socialSeen) return isContact(number);
        for (Person p : friends) if (p.number().equals(number)) return true;
        return false;
    }

    /** Demande d'ami par numéro (bulle en échec, bandeau d'une conversation). */
    public void addFriend(String number) {
        Person p = people.get(number);
        if (p != null && !p.uuid().isEmpty()) { requestFriend(p); return; }
        PhoneNet.send(Map.of("t", "friend_req", "number", number));
    }

    public Request incomingFrom(String uuid) {
        for (Request r : incoming) if (r.person().uuid().equals(uuid)) return r;
        return null;
    }

    public boolean outgoingTo(String uuid) {
        for (Request r : outgoing) if (r.person().uuid().equals(uuid)) return true;
        return false;
    }

    public boolean isBlocked(String uuid) {
        for (Request r : blocked) if (r.person().uuid().equals(uuid)) return true;
        return false;
    }

    /** Demande d'ami (ou acceptation si l'autre m'a déjà demandé). */
    public static void requestFriend(Person p) {
        if (p == null) return;
        Online on = get();
        if (on.incomingFrom(p.uuid()) != null) { friendAction("friend_accept", p.uuid()); return; }
        if (on.socialSeen) {
            // Affichage immédiat (« Envoyée »), confirmé ensuite par le relais.
            on.outgoing.removeIf(r -> r.person().uuid().equals(p.uuid()));
            on.outgoing.add(0, new Request(p, null, System.currentTimeMillis()));
        }
        PhoneNet.send(Map.of("t", "friend_req", "uuid", p.uuid()));
    }

    public static void friendAction(String t, String uuid) {
        Online on = get();
        switch (t) {
            case "friend_accept", "friend_decline" -> on.incoming.removeIf(r -> r.person().uuid().equals(uuid));
            case "friend_cancel" -> on.outgoing.removeIf(r -> r.person().uuid().equals(uuid));
            case "unblock" -> on.blocked.removeIf(r -> r.person().uuid().equals(uuid));
            default -> { }
        }
        PhoneNet.send(Map.of("t", t, "uuid", uuid));
    }

    // ---- Confidentialité ----

    public String priv(String key, String def) {
        Object v = privacy.get(key);
        return v instanceof String s ? s : def;
    }

    public boolean privOn(String key, boolean def) {
        Object v = privacy.get(key);
        return v instanceof Boolean b ? b : def;
    }

    public void setPrivacy(String key, Object value) {
        privacy.put(key, value);
        PhoneNet.send(Map.of("t", "privacy_set", "privacy", Map.of(key, value)));
    }

    /** Id de mon dernier message que ce correspondant a lu (0 si inconnu ou accusés désactivés). */
    public long readUpTo(String number) { long[] r = reads.get(number); return r == null ? 0 : r[0]; }

    public boolean isContact(String number) {
        for (Contact c : contacts) if (c.number().equals(number)) return true;
        return false;
    }

    /** UUID Mojang (sans tirets) du joueur derrière ce numéro, s'il est connu. */
    public String uuidOf(String number) {
        if (me != null && me.number().equals(number)) return me.uuid();
        Person p = people.get(number);
        return p == null ? null : p.uuid();
    }

    public boolean isOnline(String number) {
        Person p = people.get(number);
        return p != null && p.online;
    }

    /** Numéros des conversations, les plus récentes d'abord. */
    public List<String> conversations() {
        LinkedHashMap<String, Long> last = new LinkedHashMap<>();
        for (Group gr : groups.values()) last.put("g:" + gr.id(), 0L);
        for (Msg m : messages) last.put(keyOf(m), m.ts);
        for (Msg m : pending) last.put(keyOf(m), m.ts);
        List<String> out = new ArrayList<>(last.keySet());
        Map<String, Long> hidden = PhoneData.get().hiddenThreads;
        out.removeIf(k -> {
            Long h = hidden.get(k);
            if (h == null) return false;
            Msg lm = lastMessage(k);
            return lm == null || lm.id() > 0 && lm.id() <= h;
        });
        out.sort(Comparator.comparingLong((String n) -> last.get(n)).reversed());
        return out;
    }

    public String peerOf(Msg m) { return me != null && m.src.equals(me.number) ? m.dst : m.src; }

    /** Clé de conversation : numéro du correspondant, ou « g:<id> » pour un groupe. */
    public String keyOf(Msg m) { return m.isGroup() ? "g:" + m.grp : peerOf(m); }

    public static boolean isGroupKey(String key) { return key != null && key.startsWith("g:"); }

    public Group group(String key) { return isGroupKey(key) ? groups.get(key.substring(2)) : null; }

    public boolean mine(Msg m) { return me != null && m.src.equals(me.number); }

    /** Messages d'une conversation (copies d'un message de groupe fusionnées), envois en cours compris. */
    public List<Msg> thread(String key) {
        List<Msg> out = new ArrayList<>();
        Set<Long> seenGid = new HashSet<>();
        long hidden = hiddenUpTo(key);
        for (Msg m : messages) {
            if (m.id() <= hidden || !keyOf(m).equals(key)) continue;
            if (m.gid > 0 && !seenGid.add(m.gid)) continue;
            out.add(m);
        }
        for (Msg m : pending) if (keyOf(m).equals(key)) out.add(m);
        return out;
    }

    public Msg lastMessage(String key) {
        for (int i = pending.size() - 1; i >= 0; i--) if (keyOf(pending.get(i)).equals(key)) return pending.get(i);
        for (int i = messages.size() - 1; i >= 0; i--) if (keyOf(messages.get(i)).equals(key)) return messages.get(i);
        return null;
    }

    public int unread(String key) {
        long seen = PhoneData.get().readUpTo.getOrDefault(key, 0L);
        int n = 0;
        for (Msg m : messages) if (m.id > seen && !mine(m) && keyOf(m).equals(key)) n++;
        return n;
    }

    /** Nom d'une conversation : contact / pseudo, ou nom du groupe (sinon ses membres). */
    public String title(String key) {
        Group gr = group(key);
        if (gr == null) return isGroupKey(key) ? tr("Groupe") : displayName(key);
        if (gr.name() != null && !gr.name().isBlank()) return gr.name();
        List<String> names = new ArrayList<>();
        for (String n : gr.members()) if (me == null || !n.equals(me.number)) names.add(displayName(n));
        return names.isEmpty() ? tr("Groupe") : String.join(", ", names);
    }

    /** Membres d'une conversation, sans moi. */
    public List<String> others(String key) {
        Group gr = group(key);
        if (gr == null) return isGroupKey(key) ? List.of() : List.of(key);
        List<String> out = new ArrayList<>();
        for (String n : gr.members()) if (me == null || !n.equals(me.number)) out.add(n);
        return out;
    }

    public boolean has(String feature) { return features.contains(feature); }

    /** Qui écrit en ce moment dans cette conversation. */
    public List<String> typers(String key) {
        Map<String, Long> m = typing.get(key);
        if (m == null) return List.of();
        long now = System.currentTimeMillis();
        m.values().removeIf(t -> t < now);
        return new ArrayList<>(m.keySet());
    }

    public Map<String, String> reactionsOf(Msg m) {
        Map<String, String> r = reactions.get(m.canon());
        return r == null ? Map.of() : r;
    }

    // ---- Envoi --------------------------------------------------------------------------------------

    private Msg pendingMsg(String key, String body, long media, long local) {
        String grp = isGroupKey(key) ? key.substring(2) : null;
        return new Msg(-local, me.number, grp != null ? "" : key, body, System.currentTimeMillis(), media, grp, 0, local, 0);
    }

    /** Envoie un texte (avec affichage immédiat en attendant la confirmation du relais). */
    public void sendText(String key, String body) {
        if (me == null || body.isBlank()) return;
        typingSent.remove(key);
        // 0.14 : entre amis qui ont tous la messagerie pair-à-pair, le relais ne voit plus le message (copie chiffrée seulement).
        if (Chat.get().capable(key)) { Chat.get().sendText(key, body); return; }
        long local = nextLocal++;
        Map<String, Object> msg = new HashMap<>();
        if (isGroupKey(key)) { msg.put("t", "gsms"); msg.put("grp", key.substring(2)); }
        else { msg.put("t", "sms"); msg.put("to", key); }
        msg.put("body", body);
        msg.put("local", local);
        if (PhoneNet.send(msg)) pending.add(pendingMsg(key, body, 0, local));
        typingSent.remove(key);
    }

    /** Envoie une photo (JPEG réduit, quelques dizaines de Ko). */
    public void sendPhoto(String key, BufferedImage img) { sendPhoto(key, img, null); }

    /** Envoie une photo puis lance {@code after} (ex. la légende), pour garder l'ordre photo → texte. */
    public void sendPhoto(String key, BufferedImage img, Runnable after) {
        if (me == null || img == null) return;
        // 0.14 : photo uniquement en direct (jamais stockée sur le relais) ; en attente chez moi si l'autre est absent.
        if (Chat.get().capable(key)) { Chat.get().sendPhoto(key, img, after); return; }
        if (!has("media")) { error(N_("Le relais ne prend pas encore les photos")); if (after != null) after.run(); return; }
        if (isGroupKey(key) && !has("group")) { error(N_("Le relais ne gère pas encore les groupes")); return; }
        long local = nextLocal++;
        Media.put(-local, img);
        pending.add(pendingMsg(key, "[Photo]", -local, local));
        Media.encode(img, enc -> {
            if (enc == null) { error(N_("Photo trop lourde")); pending.removeIf(p -> p.local == local); if (after != null) after.run(); return; }
            Map<String, Object> msg = new HashMap<>();
            if (isGroupKey(key)) { msg.put("t", "gsms"); msg.put("grp", key.substring(2)); }
            else { msg.put("t", "sms"); msg.put("to", key); }
            msg.put("media", enc.base64());
            msg.put("mw", enc.w());
            msg.put("mh", enc.h());
            msg.put("local", local);
            if (!PhoneNet.send(msg)) pending.removeIf(p -> p.local == local);
            if (after != null) after.run();
        });
    }

    /** Crée un groupe puis appelle {@code then} avec sa clé de conversation. */
    public void createGroup(List<String> members, String name, java.util.function.Consumer<String> then) {
        if (!has("group")) { error(N_("Le relais ne gère pas encore les groupes")); return; }
        String ref = Long.toHexString(System.nanoTime());
        groupWaiters.put(ref, () -> then.accept("g:" + lastMadeGroup));
        PhoneNet.send(Map.of("t", "group_new", "members", members, "name", name == null ? "" : name, "ref", ref));
    }

    public void renameGroup(String key, String name) {
        if (isGroupKey(key)) PhoneNet.send(Map.of("t", "group_set", "id", key.substring(2), "name", name));
    }

    public void leaveGroup(String key) {
        if (isGroupKey(key)) PhoneNet.send(Map.of("t", "group_leave", "id", key.substring(2)));
    }

    /** Ajoute des amis au groupe (le relais vérifie que tout le monde est ami avec tout le monde). */
    public void addToGroup(String key, List<String> numbers) {
        if (isGroupKey(key) && !numbers.isEmpty()) PhoneNet.send(Map.of("t", "group_add", "id", key.substring(2), "members", numbers));
    }

    public void removeFromGroup(String key, String number) {
        if (isGroupKey(key)) PhoneNet.send(Map.of("t", "group_kick", "id", key.substring(2), "number", number));
    }

    /** Photo du groupe : envoyée en direct à chaque membre (jamais au relais). */
    public void setGroupPhoto(String key, BufferedImage img) {
        if (!Chat.get().capable(key)) { error(N_("Photo de groupe : tous les membres doivent avoir la dernière version du mod")); return; }
        Chat.get().setGroupPhoto(key, img);
    }

    /** Réaction (« tapback ») ; la même réaction une 2e fois la retire. */
    public void react(Msg m, String emoji) {
        if (me == null || m.pending()) return;
        String cur = reactionsOf(m).get(me.number);
        String e = emoji.equals(cur) ? "" : emoji;
        if (m.mid() != 0) { Chat.get().react(m, e, others(keyOf(m))); return; }
        if (!has("react")) { error(N_("Le relais ne gère pas encore les réactions")); return; }
        // Affichage immédiat.
        LinkedHashMap<String, String> r = reactions.computeIfAbsent(m.canon(), k -> new LinkedHashMap<>());
        if (e.isEmpty()) r.remove(me.number); else r.put(me.number, e);
        PhoneNet.send(Map.of("t", "react", "id", m.canon(), "emoji", e));
    }

    private final Map<String, Long> typingSent = new HashMap<>();

    /** Signale qu'on écrit (au plus toutes les 3 s) ou qu'on a arrêté. */
    public void typing(String key, boolean on) {
        if (me == null || key == null || !has("typing")) return;
        long now = System.currentTimeMillis();
        Long last = typingSent.get(key);
        if (on && last != null && now - last < 3000) return;
        if (!on && last == null) return;
        if (on) typingSent.put(key, now); else typingSent.remove(key);
        if (Chat.get().capable(key) && Chat.get().typing(key, on)) return;
        Map<String, Object> msg = new HashMap<>();
        msg.put("t", "typing");
        msg.put("on", on);
        if (isGroupKey(key)) msg.put("grp", key.substring(2)); else msg.put("to", key);
        PhoneNet.send(msg);
    }

    public int unreadTotal() {
        int n = 0;
        for (String c : conversations()) n += unread(c);
        return n;
    }

    public void markRead(String key) {
        Msg last = null;
        for (int i = messages.size() - 1; i >= 0; i--) if (keyOf(messages.get(i)).equals(key)) { last = messages.get(i); break; }
        if (last != null && PhoneData.get().readUpTo.getOrDefault(key, 0L) < last.id) {
            PhoneData.get().readUpTo.put(key, last.id);
            PhoneData.save();
            // Accusé de lecture (conversations à deux), si on ne l'a pas désactivé.
            if (!isGroupKey(key) && !mine(last) && PhoneData.get().settings.readReceipts && privOn("reads", true)) {
                if (last.mid() != 0) Chat.get().read(key, last.mid());
                else if (has("read")) PhoneNet.send(Map.of("t", "read", "peer", key, "upTo", last.id));
            }
        }
    }

    /** Supprime une conversation de la liste (elle revient si un nouveau message arrive). */
    public void deleteThread(String key) {
        long max = 0;
        for (Msg m : messages) if (keyOf(m).equals(key)) max = Math.max(max, m.id());
        PhoneData.get().hiddenThreads.put(key, max);
        PhoneData.save();
    }

    /** Messages masqués (conversation supprimée) jusqu'à cet id. */
    public long hiddenUpTo(String key) { return PhoneData.get().hiddenThreads.getOrDefault(key, 0L); }

    /** Marque une conversation comme non lue (le dernier message reçu redevient nouveau). */
    public void markUnread(String key) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            Msg m = messages.get(i);
            if (keyOf(m).equals(key) && !mine(m)) { PhoneData.get().readUpTo.put(key, m.id - 1); PhoneData.save(); return; }
        }
    }

    /** Suppression auto (Réglages > Stockage) : les messages plus anciens que la durée choisie ne sont plus gardés. */
    public void dropOld() {
        long cut = fr.zeffut.mcphone.client.data.Storage.cutoff();
        if (cut > 0) messages.removeIf(x -> x.ts > 0 && x.ts < cut);
        Chat.get().dropOld(cut);
    }

    /** Envoi refusé (pas amis) : bulle en échec avec « Ajouter en ami ». */
    public boolean isFailed(Msg m) { return m.pending() && failedLocal.contains(m.local) || Chat.get().isFailed(m); }

    /** Texte d'état sous mon dernier message (null = rien). */
    public String statusText(String key, Msg m) {
        if (isFailed(m)) return tr("Non distribué");
        if (m.pending()) return tr("Envoi…");
        if (m.mid() != 0) {
            switch (Chat.get().status(m)) {
                case SENDING -> { return tr("Envoi…"); }
                case WAITING -> { return tr("En attente"); }
                case SENT -> { return tr("Envoyé"); }
                default -> { }
            }
            if (VoiceNotes.is(m) && Chat.get().heardBy(m.mid())) return tr("Écouté");
            if (!isGroupKey(key)) {
                long[] r = Chat.get().reads.get(key);
                if (r != null && r[0] >= m.mid()) return tr("Lu à %s", new java.text.SimpleDateFormat("HH:mm").format(new Date(r[1])));
            }
            return tr("Distribué");
        }
        if (!isGroupKey(key)) {
            long[] r = reads.get(key);
            if (r != null && r[0] >= m.id()) return tr("Lu à %s", new java.text.SimpleDateFormat("HH:mm").format(new Date(r[1])));
        }
        return tr("Distribué");
    }

    /** Mon envoi attend-il (destinataire absent, envoi en cours) ? Pour griser la bulle. */
    public boolean isWaiting(Msg m) {
        if (m.pending()) return !isFailed(m);
        if (m.mid() == 0 || !mine(m)) return false;
        Chat.Status st = Chat.get().status(m);
        return st == Chat.Status.SENDING || st == Chat.Status.WAITING;
    }

    /** Réessaie un envoi en échec (après être devenus amis). */
    public void retryFailed(Msg m) {
        if (m.mid() != 0) { Chat.get().retry(m); return; }
        if (!m.pending() || !failedLocal.remove(m.local)) return;
        pending.removeIf(x -> x.local == m.local);
        String key = keyOf(m);
        if (m.media() != 0) { BufferedImage img = Media.get(m.media()); if (img != null) sendPhoto(key, img); }
        else sendText(key, m.body());
    }

    /**
     * Demande d'ami, si cette version du mod la connaît (méthode ajoutée par la mise à jour « amis ») ; false sinon.
     */
    public boolean friendsSupported() { return friendMethod() != null; }

    public boolean askFriend(String number) {
        java.lang.reflect.Method mt = friendMethod();
        if (mt == null) return false;
        try { mt.invoke(this, number); return true; } catch (Exception e) { return false; }
    }

    private java.lang.reflect.Method friendMethod() {
        for (String n : new String[]{"addFriend", "requestFriend", "friendRequest", "sendFriendRequest"}) {
            try { return getClass().getMethod(n, String.class); } catch (NoSuchMethodException ignored) { }
        }
        return null;
    }

    public void error(String msg) {
        lastError = fr.zeffut.mcphone.client.ui.I18n.trMsg(msg);
        lastErrorAt = System.currentTimeMillis();
    }

    /** Erreur récente (moins de 4 s) à afficher, ou null. */
    public String recentError() {
        return lastError != null && System.currentTimeMillis() - lastErrorAt < 4000 ? lastError : null;
    }

    // ---- Messages du relais -------------------------------------------------------------------------

    void handle(String t, JsonObject m) {
        switch (t) {
            case "auth_ok" -> {
                setMe(m.getAsJsonObject("me"));
                features.clear();
                if (m.has("features") && m.get("features").isJsonArray()) for (JsonElement e : m.getAsJsonArray("features")) features.add(e.getAsString());
                pending.clear();
                failedLocal.clear();
                if (me != null) Chat.get().onAuth(me.uuid());
            }
            case "state" -> {
                setMe(m.getAsJsonObject("me"));
                messages.clear();
                for (JsonElement e : m.getAsJsonArray("messages")) messages.add(msg(e.getAsJsonObject()));
                dropOld();
                contacts(m);
                txs(m.getAsJsonArray("txs"));
                groups.clear();
                if (m.has("groups")) for (JsonElement e : m.getAsJsonArray("groups")) group(e.getAsJsonObject());
                reactions.clear();
                if (m.has("reactions")) for (JsonElement e : m.getAsJsonArray("reactions")) {
                    JsonObject o = e.getAsJsonObject();
                    reactions.computeIfAbsent(o.get("id").getAsLong(), k -> new LinkedHashMap<>()).put(str(o, "number"), str(o, "emoji"));
                }
                if (m.has("reads")) for (JsonElement e : m.getAsJsonArray("reads")) {
                    JsonObject o = e.getAsJsonObject();
                    reads.put(str(o, "by"), new long[]{o.get("upTo").getAsLong(), o.get("ts").getAsLong()});
                }
                // Messages pair-à-pair gardés sur ce PC (le relais ne les connaît pas).
                Chat.get().mergeInto(this);
                if (!synced) notifyUnread();
                synced = true;
            }
            case "sms" -> {
                Msg msg = msg(m.getAsJsonObject("msg"));
                if (m.has("peer") && m.get("peer").isJsonObject()) person(m.getAsJsonObject("peer"));
                if (m.has("local") && m.get("local").isJsonPrimitive() && m.get("local").getAsJsonPrimitive().isNumber()) {
                    long local = m.get("local").getAsLong();
                    if (pending.removeIf(p -> p.local == local)) confirmed.put(msg.canon(), local);
                    failedLocal.remove(local);
                    BufferedImage img = Media.get(-local);
                    if (img != null && msg.media > 0) Media.adopt(msg.media, img, -local);
                }
                incoming(msg, m.has("quiet") && m.get("quiet").getAsBoolean());
            }
            case "media" -> Media.received(m, this);
            case "group" -> {
                group(m.getAsJsonObject("group"));
                if (m.has("people")) for (JsonElement e : m.getAsJsonArray("people")) person(e.getAsJsonObject());
                String gid = str(m.getAsJsonObject("group"), "id");
                // J'ai ajouté des membres : ils reçoivent la photo du groupe (en direct).
                if (m.has("added") && me != null && me.number.equals(str(m, "by"))) {
                    List<String> added = new ArrayList<>();
                    for (JsonElement e : m.getAsJsonArray("added")) added.add(e.getAsString());
                    Chat.get().queueGroupPhoto(gid, added);
                }
            }
            case "group_made" -> {
                lastMadeGroup = str(m, "id");
                Runnable w = groupWaiters.remove(str(m, "ref"));
                if (w != null) w.run();
            }
            case "group_left" -> {
                Group gone = groups.remove(str(m, "id"));
                if (m.has("kicked") && m.get("kicked").getAsBoolean() && gone != null)
                    PhoneOS.get().notify("messages", title0(gone), tr("%s t'a retiré du groupe", displayName(str(m, "by"))));
            }
            case "react" -> {
                long id = m.get("id").getAsLong();
                String who = str(m, "number"), e = str(m, "emoji");
                LinkedHashMap<String, String> r = reactions.computeIfAbsent(id, k -> new LinkedHashMap<>());
                if (e.isEmpty()) r.remove(who); else { r.remove(who); r.put(who, e); }
                reacted(id, who, e);
            }
            case "read" -> reads.put(str(m, "by"), new long[]{m.get("upTo").getAsLong(), m.get("ts").getAsLong()});
            case "typing" -> typingFrom(str(m, "from"), m.has("grp") ? str(m, "grp") : null, m.get("on").getAsBoolean());
            // ---- Messagerie pair-à-pair (0.14) ----
            case "dsig" -> { if (m.has("d") && m.get("d").isJsonObject()) Chat.get().onSignal(str(m, "from"), m.getAsJsonObject("d")); }
            case "tun" -> Chat.get().onTunnel(str(m, "from"), str(m, "b"));
            case "tun_off" -> Chat.get().onTunnelOff(str(m, "to"));
            case "box_slow", "test_aged" -> { }
            case "box" -> Chat.get().onBox(m.getAsJsonArray("items"));
            case "box_ok" -> Chat.get().onBoxOk(str(m, "to"), str(m, "mid"));
            case "box_done" -> Chat.get().onBoxDone(str(m, "to"), m.getAsJsonArray("mids"));
            case "pk" -> {
                String n = str(m, "number"), k = str(m, "pk");
                if (!n.isEmpty() && !k.isEmpty()) { pks.put(n, k); Chat.get().retryDeferred(); }
            }
            case "contacts" -> contacts(m);
            case "search" -> {
                searchQuery = str(m, "q");
                searchResults.clear();
                for (JsonElement e : m.getAsJsonArray("people")) searchResults.add(person(e.getAsJsonObject()));
            }
            case "nearby" -> {
                nearby.clear();
                for (JsonElement e : m.getAsJsonArray("people")) nearby.add(person(e.getAsJsonObject()));
                nearbyAt = System.currentTimeMillis();
            }
            case "share" -> {
                Person p = person(m.getAsJsonObject("peer"));
                if (isContact(p.number()) || isFriendUuid(p.uuid())) return;
                if (socialSeen) {
                    // La fiche arrive avec une demande d'ami : elle est listée dans Contacts, à accepter d'un geste.
                    PhoneOS.get().notify("contacts", p.name(), tr("t'envoie sa fiche. Ouvre Contacts pour accepter."));
                    return;
                }
                shares.removeIf(x -> x.number().equals(p.number()));
                shares.add(0, p);
                PhoneOS.get().notify("contacts", p.name(), tr("t'envoie sa fiche de contact. Ouvre Contacts pour l'ajouter."));
            }
            case "shared" -> {
                Person p = person(m.getAsJsonObject("peer"));
                PhoneOS.get().notify("contacts", tr("Fiche envoyée"), tr("Ta fiche a été envoyée à %s.", p.name()));
            }
            case "lookup" -> {
                lookupQuery = str(m, "query");
                lookup = m.get("person").isJsonObject() ? person(m.getAsJsonObject("person")) : null;
            }
            // Blocstagram supprimé (0.14) : anciens messages du relais ignorés.
            case "post", "feed", "post_image", "like", "post_del" -> { }
            case "bank" -> {
                setMe(m.getAsJsonObject("me"));
                txs(m.getAsJsonArray("txs"));
                if (m.has("sent")) { lastSent = m.getAsJsonObject("sent"); lastSentAt = System.currentTimeMillis(); }
                if (m.has("received")) {
                    JsonObject r = m.getAsJsonObject("received");
                    Person from = person(r.getAsJsonObject("from"));
                    PhoneOS.get().notify("bank", tr("Virement reçu"), tr("+%d ém de %s", r.get("amount").getAsLong(), displayName(from.number())));
                }
            }
            case "social" -> social(m);
            case "privacy" -> {
                privacy.clear();
                for (Map.Entry<String, JsonElement> e : m.getAsJsonObject("privacy").entrySet()) {
                    JsonElement v = e.getValue();
                    if (v.isJsonPrimitive() && v.getAsJsonPrimitive().isBoolean()) privacy.put(e.getKey(), v.getAsBoolean());
                    else if (v.isJsonPrimitive()) privacy.put(e.getKey(), v.getAsString());
                }
                boolean first = !privacyLoaded;
                privacyLoaded = true;
                if (!m.get("set").getAsBoolean()) {
                    // Première connexion avec cette version : réglages anti-spam recommandés.
                    PhoneNet.send(Map.of("t", "privacy_set", "privacy", Map.of()));
                    if (first) PhoneOS.get().notify("contacts", tr("Amis seulement"),
                            tr("Pour ta sécurité, seuls tes amis peuvent t'écrire, t'appeler ou te payer. Ajoute-les dans Contacts."));
                }
                boolean show = !"nobody".equals(priv("phone", "all"));
                if (PhoneData.get().settings.showToOthers != show && !first) { PhoneData.get().settings.showToOthers = show; PhoneData.save(); }
            }
            case "friend_event" -> {
                Person p = person(m.getAsJsonObject("peer"));
                String note = str(m, "note");
                if ("request".equals(str(m, "kind"))) {
                    PhoneOS.get().notify("contacts", p.name(), tr("veut être ton ami"));
                } else {
                    PhoneOS.get().notify("contacts", p.name(), tr("a accepté ta demande. Vous êtes amis !"));
                    PhoneOS.playSound(net.minecraft.sounds.SoundEvents.PLAYER_LEVELUP, 1.6f, 0.35f);
                }
            }
            case "friend_sent" -> {
                Person p = person(m.getAsJsonObject("peer"));
                if (!m.get("friend").getAsBoolean()) PhoneOS.get().notify("contacts", tr("Demande envoyée"), tr("%s doit l'accepter pour que vous soyez amis.", p.name()));
            }
            case "bank_audit" -> { }
            case "error" -> {
                String ref = str(m, "ref");
                boolean sms = "sms".equals(ref);
                Long local = m.has("local") && m.get("local").isJsonPrimitive() && m.get("local").getAsJsonPrimitive().isNumber()
                        ? m.get("local").getAsLong() : null;
                boolean notFriend = m.has("notFriend") && m.get("notFriend").isJsonPrimitive() && m.get("notFriend").getAsBoolean();
                String peerNumber = null;
                if (m.has("peer") && m.get("peer").isJsonObject()) peerNumber = person(m.getAsJsonObject("peer")).number();
                if ("dsig".equals(ref)) break; // signalisation refusée : la file locale réessaiera (ou la copie échouera)
                // Copie chiffrée refusée (pas amis) : la bulle passe en échec.
                if (sms && m.has("mid") && !m.get("mid").isJsonNull() && peerNumber != null) {
                    Chat.get().onRefused(peerNumber, str(m, "mid"));
                    error(str(m, "msg"));
                    break;
                }
                error(str(m, "msg"));
                if (sms && !pending.isEmpty()) {
                    Msg target = null;
                    if (local != null) for (Msg x : pending) if (x.local == local) target = x;
                    if (target == null) for (int i = pending.size() - 1; i >= 0; i--) if (!failedLocal.contains(pending.get(i).local)) { target = pending.get(i); break; }
                    if (target != null) {
                        // Pas amis : la bulle reste, en échec, avec « Ajouter en ami ». Autre refus : elle disparaît.
                        if (notFriend) failedLocal.add(target.local);
                        else pending.remove(target);
                    }
                }
                // Demande d'ami refusée par le relais : on resynchronise la liste.
                if ("friend".equals(ref)) PhoneNet.send(Map.of("t", "sync_social"));
            }
            case "kicked" -> error(str(m, "reason"));
            default -> { if (!fr.zeffut.mcphone.client.music.Party.get().handle(t, m)) Calls.get().handle(t, m); }
        }
    }

    /** Nouveau message (relais ou pair-à-pair) : ajouté, notifié, « écrit… » effacé. */
    void incoming(Msg msg, boolean quiet) {
        messages.add(msg);
        if (me == null || msg.src.equals(me.number) || quiet) return;
        String key = keyOf(msg);
        Map<String, Long> ty = typing.get(key);
        if (ty != null) ty.remove(msg.src);
        PhoneOS os = PhoneOS.get();
        fr.zeffut.mcphone.client.apps.MessagesApp app = os.app("messages");
        String body = msg.media != 0 ? tr("Photo") : VoiceNotes.is(msg) ? tr("Message audio") : msg.body;
        if (os.current() != app || !key.equals(app.openThread())) {
            os.notify("messages", msg.isGroup() ? title(key) : displayName(msg.src), msg.isGroup() ? displayName(msg.src) + " : " + body : body,
                    () -> { if (app != null) app.openWith(key); });
        } else markRead(key);
        if (app != null) app.arrived(msg);
    }

    /** Réaction reçue : animation et notification si c'est sur un de mes messages. */
    void reacted(long id, String who, String e) {
        if (me == null || who.equals(me.number) || e.isEmpty()) return;
        for (Msg x : messages) if (x.canon() == id && mine(x)) {
            PhoneOS os = PhoneOS.get();
            fr.zeffut.mcphone.client.apps.MessagesApp app = os.app("messages");
            if (app != null) app.reacted(id);
            if (os.current() != app || !keyOf(x).equals(app.openThread()))
                os.notify("messages", displayName(who), tr("%s « %s »", reactionText(e), x.media != 0 ? tr("une photo") : VoiceNotes.is(x) ? tr("un message audio") : x.body));
            break;
        }
    }

    void typingFrom(String from, String grp, boolean on) {
        String key = grp != null && !grp.isEmpty() ? "g:" + grp : from;
        Map<String, Long> t2 = typing.computeIfAbsent(key, k -> new HashMap<>());
        if (on) t2.put(from, System.currentTimeMillis() + 6000);
        else t2.remove(from);
    }

    private String title0(Group gr) {
        return gr.name() != null && !gr.name().isBlank() ? gr.name() : tr("Groupe");
    }

    private void notifyUnread() {
        int n = unreadTotal();
        if (n > 0) {
            PhoneOS.get().notify("messages", tr("Messages"), trn(n, "%d nouveau message", "%d nouveaux messages"));
        }
    }

    private void setMe(JsonObject o) {
        me = new Person(str(o, "uuid"), str(o, "name"), str(o, "number"), true);
        balance = o.get("balance").getAsLong();
        dailyReady = o.has("dailyReady") && o.get("dailyReady").getAsBoolean();
        people.put(me.number(), me);
    }

    private void contacts(JsonObject m) {
        if (socialSeen) {
            if (m.has("people")) for (JsonElement e : m.getAsJsonArray("people")) person(e.getAsJsonObject());
            return;
        }
        contacts.clear();
        for (JsonElement e : m.getAsJsonArray("contacts")) {
            JsonObject o = e.getAsJsonObject();
            contacts.add(new Contact(str(o, "number"), str(o, "name")));
        }
        if (m.has("people")) for (JsonElement e : m.getAsJsonArray("people")) person(e.getAsJsonObject());
        shares.removeIf(p -> isContact(p.number()));
    }

    private void social(JsonObject m) {
        socialSeen = true;
        friends.clear();
        contacts.clear();
        pks.clear();
        for (JsonElement e : m.getAsJsonArray("friends")) {
            JsonObject o = e.getAsJsonObject();
            Person p = person(o);
            friends.add(p);
            if (o.has("pk") && !o.get("pk").isJsonNull()) pks.put(p.number(), o.get("pk").getAsString());
            String nick = str(o, "nick");
            contacts.add(new Contact(p.number(), nick.isEmpty() ? p.name() : nick));
        }
        contacts.sort(Comparator.comparing((Contact c) -> c.name().toLowerCase(Locale.ROOT)));
        requests(m.getAsJsonArray("incoming"), incoming);
        requests(m.getAsJsonArray("outgoing"), outgoing);
        requests(m.getAsJsonArray("blocked"), blocked);
        shares.removeIf(p -> isFriendUuid(p.uuid()) || incomingFrom(p.uuid()) != null);
        Chat.get().retryDeferred();
    }

    private void requests(JsonArray arr, List<Request> out) {
        out.clear();
        for (JsonElement e : arr) {
            JsonObject o = e.getAsJsonObject();
            out.add(new Request(person(o), str(o, "note"), o.has("ts") ? o.get("ts").getAsLong() : 0));
        }
    }

    private void txs(JsonArray arr) {
        txs.clear();
        for (JsonElement e : arr) {
            JsonObject o = e.getAsJsonObject();
            txs.add(new Tx(o.get("id").getAsLong(), o.get("amount").getAsLong(), str(o, "memo"), o.get("ts").getAsLong(),
                    str(o, "srcName"), str(o, "srcNumber"), str(o, "dstName"), str(o, "dstNumber"), o.get("incoming").getAsBoolean()));
        }
    }

    public Person personOf(JsonObject o) { return person(o); }

    Person person(JsonObject o) {
        Person p = new Person(str(o, "uuid"), str(o, "name"), str(o, "number"), o.has("online") && o.get("online").getAsBoolean());
        if (!p.number().isEmpty()) people.put(p.number(), p);
        return p;
    }

    private static Msg msg(JsonObject o) {
        return new Msg(o.get("id").getAsLong(), str(o, "src"), str(o, "dst"), str(o, "body"), o.get("ts").getAsLong(),
                num(o, "media"), o.has("grp") && !o.get("grp").isJsonNull() ? o.get("grp").getAsString() : null, num(o, "gid"), 0, 0);
    }

    private static long num(JsonObject o, String k) {
        return o.has(k) && o.get(k).isJsonPrimitive() && o.get(k).getAsJsonPrimitive().isNumber() ? o.get(k).getAsLong() : 0;
    }

    private void group(JsonObject o) {
        List<String> members = new ArrayList<>();
        for (JsonElement e : o.getAsJsonArray("members")) members.add(e.getAsString());
        groups.put(str(o, "id"), new Group(str(o, "id"), str(o, "name"), members));
    }

    /** Texte d'une réaction (notifications, aperçus). */
    public static String reactionText(String e) {
        return switch (e) {
            case "heart" -> tr("A adoré");
            case "like" -> tr("A aimé");
            case "dislike" -> tr("N'a pas aimé");
            case "haha" -> tr("A ri de");
            case "emph" -> tr("A souligné");
            case "question" -> tr("S'interroge sur");
            default -> tr("A réagi à");
        };
    }

    static String str(JsonObject o, String k) {
        return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsString() : "";
    }
}
