package fr.zeffut.mcphone.client.music;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import fr.zeffut.mcphone.PhoneMod;
import net.minecraft.client.Minecraft;
import net.minecraft.client.sounds.WeighedSoundEvents;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.JukeboxSong;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Stream;

/** Bibliothèque : disques du jeu + sons personnels du dossier {@code mcphone/musique}. */
public final class Library {
    private static final Library INSTANCE = new Library();
    private static final Gson GSON = new GsonBuilder().create();
    static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "MCPhone-Bibliotheque");
        t.setDaemon(true);
        return t;
    });

    public static Library get() { return INSTANCE; }

    private volatile List<Track> discs = List.of();
    private volatile List<Track> mine = List.of();
    private volatile boolean scanning;
    private volatile long scannedAt;
    private volatile long folderStamp = -1;
    private final Map<Identifier, BufferedImage> discArt = new HashMap<>();

    private Library() {}

    public static Path folder() {
        return Minecraft.getInstance().gameDirectory.toPath().resolve("mcphone").resolve("musique");
    }

    static Path cacheDir() {
        return Minecraft.getInstance().gameDirectory.toPath().resolve("mcphone").resolve(".cache").resolve("musique");
    }

    public List<Track> discs() { return discs; }

    public List<Track> mine() { return mine; }

    public boolean scanning() { return scanning; }

    // ---- Disques ---------------------------------------------------------------------------------

    public void loadDiscs() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || !discs.isEmpty()) return;
        List<Track> out = new ArrayList<>();
        RandomSource rnd = RandomSource.create(0);
        mc.level.registryAccess().lookupOrThrow(Registries.JUKEBOX_SONG).listElements().forEach(h -> {
            JukeboxSong s = h.value();
            String desc = s.description().getString();
            String artist = "Minecraft", title = desc;
            int dash = desc.indexOf(" - ");
            if (dash > 0) { artist = desc.substring(0, dash); title = desc.substring(dash + 3); }
            Identifier key = h.key().identifier();
            Identifier soundId = s.soundEvent().value().location();
            WeighedSoundEvents ev = mc.getSoundManager().getSoundEvent(soundId);
            if (ev == null) return;
            Identifier file = ev.getSound(rnd).getPath();
            Identifier item = Identifier.fromNamespaceAndPath(key.getNamespace(), "textures/item/music_disc_" + key.getPath() + ".png");
            out.add(new Track(Track.Kind.DISC, key.toString(), title, artist, fr.zeffut.mcphone.client.ui.I18n.tr("Disques"), s.lengthInSeconds(), null, file, item));
        });
        out.sort(Comparator.comparing((Track t) -> t.title, String.CASE_INSENSITIVE_ORDER));
        discs = List.copyOf(out);
    }

    public Track disc(String key) {
        loadDiscs();
        for (Track t : discs) if (t.id.equals(key)) return t;
        return null;
    }

    /** Texture pixelisée du disque (16 x 16), ou null. */
    public BufferedImage discArt(Track t) {
        if (t.discItem == null) return null;
        synchronized (discArt) {
            if (discArt.containsKey(t.discItem)) return discArt.get(t.discItem);
            BufferedImage img = null;
            try (InputStream in = Minecraft.getInstance().getResourceManager().open(t.discItem)) {
                img = ImageIO.read(in);
            } catch (Exception ignored) { }
            discArt.put(t.discItem, img);
            return img;
        }
    }

    // ---- Mes sons -------------------------------------------------------------------------------

    record Entry(long size, long mtime, String title, String artist, String album, double dur) {}

    /** Relit le dossier si son contenu a changé (appelé souvent : peu coûteux). */
    public void refresh(boolean force) {
        if (scanning) return;
        long now = System.currentTimeMillis();
        if (!force && now - scannedAt < 2000) return;
        scannedAt = now;
        scanning = true;
        IO.execute(() -> {
            try { scan(force); } catch (Exception e) { PhoneMod.LOG.warn("Lecture du dossier musique impossible", e); }
            finally { scanning = false; }
        });
    }

    private long stamp(List<Path> files) {
        long h = files.size();
        for (Path p : files) {
            try { h = h * 31 + p.toString().hashCode() * 17L + Files.size(p) + Files.getLastModifiedTime(p).toMillis(); } catch (Exception ignored) { }
        }
        return h;
    }

    private void scan(boolean force) throws Exception {
        Path dir = folder();
        Files.createDirectories(dir);
        List<Path> files;
        try (Stream<Path> s = Files.walk(dir, 4)) {
            files = s.filter(Files::isRegularFile).filter(p -> Decoder.supported(p.getFileName().toString()))
                    .filter(p -> !p.getFileName().toString().startsWith(".")).sorted().toList();
        }
        long st = stamp(files);
        if (!force && st == folderStamp) return;
        folderStamp = st;
        Path idx = dir.resolve(".index.json");
        Map<String, Entry> index = new HashMap<>();
        try { if (Files.exists(idx)) index = GSON.fromJson(Files.readString(idx), new TypeToken<Map<String, Entry>>() {}.getType()); } catch (Exception ignored) { }
        if (index == null) index = new HashMap<>();
        Map<String, Track> old = new HashMap<>();
        for (Track t : mine) old.put(t.id, t);
        Map<String, Entry> next = new HashMap<>();
        List<Track> out = new ArrayList<>();
        for (Path p : files) {
            String rel = dir.relativize(p).toString().replace('\\', '/');
            long size = Files.size(p), mtime = Files.getLastModifiedTime(p).toMillis();
            Entry e = index.get(rel);
            if (e == null || e.size != size || e.mtime != mtime) {
                Tags tg = Tags.read(p);
                e = new Entry(size, mtime, tg.title, tg.artist, tg.album, tg.duration);
            }
            next.put(rel, e);
            Track prev = old.get(rel);
            if (prev != null && prev.duration == e.dur && prev.title.equals(e.title)) { out.add(prev); continue; }
            out.add(new Track(Track.Kind.LOCAL, rel, e.title, e.artist, e.album, e.dur, p, null, null));
        }
        out.sort(Comparator.comparing((Track t) -> t.title, String.CASE_INSENSITIVE_ORDER));
        mine = List.copyOf(out);
        try { Files.writeString(idx, GSON.toJson(next)); } catch (Exception ignored) { }
    }

    /** Copie des fichiers glissés sur la fenêtre du jeu dans le dossier musique. Renvoie le nombre importé. */
    public int importFiles(List<Path> paths) {
        int n = 0;
        try {
            Path dir = folder();
            Files.createDirectories(dir);
            for (Path p : paths) {
                if (!Files.isRegularFile(p) || !Decoder.supported(p.getFileName().toString())) continue;
                Path dst = dir.resolve(p.getFileName().toString());
                if (Files.exists(dst) && Files.size(dst) == Files.size(p)) { n++; continue; }
                Files.copy(p, dst, StandardCopyOption.REPLACE_EXISTING);
                n++;
            }
        } catch (Exception e) {
            PhoneMod.LOG.warn("Import de musique impossible", e);
        }
        refresh(true);
        return n;
    }

    public void openFolder() {
        try {
            Files.createDirectories(folder());
            fr.zeffut.mcphone.compat.Sys.openPath(folder());
        } catch (Exception e) {
            PhoneMod.LOG.warn("Ouverture du dossier musique impossible", e);
        }
    }

    // ---- Pochettes et empreintes (en tâche de fond) ----------------------------------------------

    /** Demande le chargement de la pochette (une fois). */
    public void cover(Track t) {
        if (t.coverLoaded || t.file == null) return;
        t.coverLoaded = true;
        IO.execute(() -> {
            Tags tg = Tags.read(t.file);
            t.coverBytes = tg.cover;
            t.cover = Tags.image(tg.cover);
        });
    }

    static String sha1(Path p) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-1");
        try (InputStream in = Files.newInputStream(p)) {
            byte[] b = new byte[65536];
            for (int n; (n = in.read(b)) > 0; ) md.update(b, 0, n);
        }
        return HexFormat.of().formatHex(md.digest());
    }

    /** Empreinte du fichier (calculée une seule fois, à appeler hors du fil du jeu). */
    static String sha1(Track t) throws Exception {
        if (t.sha1 == null) t.sha1 = sha1(t.file);
        return t.sha1;
    }
}
