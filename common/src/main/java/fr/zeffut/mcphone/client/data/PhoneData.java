package fr.zeffut.mcphone.client.data;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import fr.zeffut.mcphone.PhoneMod;
import net.minecraft.client.Minecraft;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Données locales du téléphone (réglages, notes, repères GPS…), stockées dans
 * {@code config/mcphone/phone.json}. Tout reste sur l'ordinateur du joueur.
 */
public final class PhoneData {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static PhoneData instance;
    private static long dirtySince = -1;

    public Settings settings = new Settings();
    public List<Note> notes = new ArrayList<>();
    /** Repères GPS par monde / serveur (clé = {@link #worldKey()}). */
    public Map<String, List<Waypoint>> waypoints = new HashMap<>();
    /** Dernier SMS lu par conversation (numéro -> id du message). */
    public Map<String, Long> readUpTo = new HashMap<>();
    /** Journal des appels (le plus récent en premier). */
    public List<CallLog> calls = new ArrayList<>();
    /** Contacts favoris (numéros), affichés en haut de Contacts. */
    public List<String> favorites = new ArrayList<>();
    /** Photos favorites (noms de fichiers). */
    public List<String> favoritePhotos = new ArrayList<>();
    /** Conversations supprimées : clé -> dernier id masqué (elles réapparaissent avec un nouveau message). */
    public Map<String, Long> hiddenThreads = new HashMap<>();
    /** Photos de messages déjà rangées dans la galerie (ids du relais) : on ne les y remet pas si elles en sont supprimées. */
    public Set<Long> galleryMedia = new HashSet<>();
    /** Enregistrements du Dictaphone (le plus récent en premier) ; le son est dans config/mcphone/memos/<id>.mcv. */
    public List<Memo> memos = new ArrayList<>();

    public static final class Memo {
        public long id;
        public String name = "";
        public long created;
        public long ms;
        /** Forme d'onde (0..1). */
        public float[] bars = new float[0];
    }

    /** Navigateur : favoris (null = favoris par défaut) et historique (le plus récent en premier). */
    public List<WebLink> webFavorites = null;
    public List<WebLink> webHistory = new ArrayList<>();

    public static final class WebLink {
        public String title, url;
        public long ts;
        public WebLink() {}
        public WebLink(String title, String url) { this.title = title; this.url = url; this.ts = System.currentTimeMillis(); }
    }

    public static final class CallLog {
        public String number;
        public boolean outgoing, video, missed;
        public long ts;
        public int seconds;
        /** Appel de groupe : nombre d'autres participants (0 = à deux). */
        public int group;
    }

    public static final class Settings {
        public int wallpaper = 0;
        /** Chemin d'une photo de la galerie utilisée comme fond (prioritaire si non vide). */
        public String wallpaperPhoto = "";
        public boolean dark = false;
        /** true = heure réelle, false = heure du jeu. */
        public boolean realTime = true;
        public boolean clickSounds = true;
        public float musicVolume = 0.8f;
        /** Musique : ramène tous les sons (et le son partagé d'un ami) au même niveau d'écoute. */
        public boolean normalizeVolume = true;
        public boolean notifications = true;
        /** Ordre des icônes de l'écran d'accueil (null = ordre par défaut). */
        public java.util.List<String> homeOrder = null;
        /** Les joueurs du même serveur (avec le mod) voient le téléphone en main. */
        public boolean showToOthers = true;
        /** Chat ouvert : le téléphone tenu en main se manipule à la souris. */
        public boolean chatTouch = true;
        /** Taille et décalage du téléphone tenu en main (réglages Mod Menu). */
        public float handScale = 1f, handX = 0f, handY = 0f;
        /** Adresse du relais (vide = relais officiel). */
        public String relay = "";
        /** Appels et FaceTime en direct (pair-à-pair) avec tes contacts : meilleure qualité, l'autre voit ton IP. */
        public boolean directCalls = true;
        /** Télécharge et installe tout seul la dernière version du mod (releases GitHub). */
        public boolean autoUpdate = true;
        /** Micro utilisé en appel (nom OpenAL) ; vide = micro par défaut. Indépendant de Simple Voice Chat. */
        public String micDevice = "";
        /** Zoom des pages web (Navigateur, YouTube, ChatGPT…), en %. */
        public int webZoom = 80;
        /** Sonnerie et son des messages (index dans Tones). */
        public int ringtone = 0, messageTone = 0;
        /** Ne pas déranger : appels refusés automatiquement (sauf favoris), notifications silencieuses. */
        public boolean dnd = false;
        /** Messages : prévenir l'expéditeur quand on a lu ses messages. */
        public boolean readReceipts = true;
        /** Île sur l'écran de jeu (appel, FaceTime, musique…) quand le téléphone est rangé, et sa position. */
        public boolean overlay = true;
        /** Migrations des touches par défaut déjà faites. */
        public int keysVersion = 0;
        public float overlayX = 0.5f, overlayY = 0.015f;
        /** Appareil photo : distance (blocs) et angle (degrés) du selfie, grille, format 16:9. */
        public float selfieDistance = 1.45f, selfieAngle = 0f;
        public boolean cameraGrid = true, wide = false;
        /** Stockage : qualité des photos (0 = efficace, 1 = haute, 2 = maximale). */
        public int photoQuality = 1;
        /** Suppression auto des anciens médias et messages : 0 = jamais, 30 = 30 jours, 365 = 1 an. */
        public int keepDays = 0;
        /** Langue du téléphone : « auto » = langue du jeu, sinon code Minecraft (en_us, fr_fr…). */
        public String language = "auto";
        /** Télécharger tout seul les photos reçues (sinon « Toucher pour télécharger »). */
        public boolean autoDownload = true;
    }

    public static final class Note {
        public String id = UUID.randomUUID().toString();
        public String text = "";
        public long updated = System.currentTimeMillis();

        public String title() {
            String t = text.strip();
            int nl = t.indexOf('\n');
            if (nl >= 0) t = t.substring(0, nl);
            return t.isEmpty() ? fr.zeffut.mcphone.client.ui.I18n.tr("Nouvelle note") : t;
        }
    }

    public static final class Waypoint {
        public String name;
        public int x, y, z;
        public String dimension;

        public Waypoint() {}

        public Waypoint(String name, int x, int y, int z, String dimension) {
            this.name = name; this.x = x; this.y = y; this.z = z; this.dimension = dimension;
        }
    }

    private PhoneData() {}

    public static PhoneData get() {
        if (instance == null) load();
        return instance;
    }

    private static Path file() {
        return Minecraft.getInstance().gameDirectory.toPath().resolve("config").resolve("mcphone").resolve("phone.json");
    }

    private static void load() {
        Path f = file();
        try {
            if (Files.exists(f)) {
                instance = GSON.fromJson(Files.readString(f, StandardCharsets.UTF_8), PhoneData.class);
            }
        } catch (Exception e) {
            PhoneMod.LOG.warn("Lecture de {} impossible, données réinitialisées", f, e);
        }
        if (instance == null) instance = new PhoneData();
        if (instance.settings == null) instance.settings = new Settings();
        if (instance.notes == null) instance.notes = new ArrayList<>();
        if (instance.waypoints == null) instance.waypoints = new HashMap<>();
        if (instance.readUpTo == null) instance.readUpTo = new HashMap<>();
        if (instance.calls == null) instance.calls = new ArrayList<>();
        if (instance.favorites == null) instance.favorites = new ArrayList<>();
        if (instance.favoritePhotos == null) instance.favoritePhotos = new ArrayList<>();
        if (instance.hiddenThreads == null) instance.hiddenThreads = new HashMap<>();
        if (instance.galleryMedia == null) instance.galleryMedia = new HashSet<>();
        if (instance.memos == null) instance.memos = new ArrayList<>();
    }

    /** Marque les données comme modifiées ; elles sont écrites peu après (voir {@link #tick()}). */
    public static void save() {
        if (dirtySince < 0) dirtySince = System.currentTimeMillis();
    }

    public static void tick() {
        Storage.autoClean(false);
        if (dirtySince >= 0 && System.currentTimeMillis() - dirtySince > 1500) flush();
    }

    public static void flush() {
        if (instance == null) return;
        dirtySince = -1;
        Path f = file();
        try {
            Files.createDirectories(f.getParent());
            Path tmp = f.resolveSibling("phone.json.tmp");
            Files.writeString(tmp, GSON.toJson(instance), StandardCharsets.UTF_8);
            Files.move(tmp, f, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            PhoneMod.LOG.warn("Écriture de {} impossible", f, e);
        }
    }

    /** Identifiant du monde / serveur courant, pour ranger les repères. */
    public static String worldKey() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.getSingleplayerServer() != null) {
            return "solo:" + mc.getSingleplayerServer().getWorldData().getLevelName();
        }
        if (mc.getCurrentServer() != null) return "serveur:" + mc.getCurrentServer().ip;
        return "inconnu";
    }

    public List<Waypoint> currentWaypoints() {
        return waypoints.computeIfAbsent(worldKey(), k -> new ArrayList<>());
    }
}
