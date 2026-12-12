package fr.zeffut.mcphone.client.music;

import net.minecraft.resources.Identifier;

import java.awt.image.BufferedImage;
import java.nio.file.Path;

/** Un morceau jouable : disque du jeu, fichier personnel ou fichier reçu d'un ami (écoute en groupe). */
public final class Track {
    public enum Kind { DISC, LOCAL, SHARED }

    public final Kind kind;
    /** Disque : clé du registre (minecraft:cat). Fichier : chemin relatif dans le dossier. Partagé : empreinte sha1. */
    public final String id;
    public final String title, artist, album;
    public volatile double duration;
    /** Fichier audio (LOCAL / SHARED). */
    public final Path file;
    /** Son du disque (fichier .ogg dans les ressources) et texture de l'objet disque. */
    public final Identifier sound, discItem;
    /** Pochette (null = pochette générée). Chargée en tâche de fond. */
    public volatile BufferedImage cover;
    volatile byte[] coverBytes;
    volatile boolean coverLoaded;
    /** Empreinte sha1 du fichier (pour l'écoute en groupe), calculée à la demande. */
    volatile String sha1;

    public Track(Kind kind, String id, String title, String artist, String album, double duration, Path file, Identifier sound, Identifier discItem) {
        this.kind = kind;
        this.id = id;
        this.title = title == null ? "?" : title;
        this.artist = artist == null ? "" : artist;
        this.album = album;
        this.duration = duration;
        this.file = file;
        this.sound = sound;
        this.discItem = discItem;
    }

    public String key() { return kind + ":" + id; }

    public boolean sameAs(Track o) { return o != null && o.key().equals(key()); }
}
