package fr.zeffut.mcphone.client.music;

/** Ce que « j'écoute » en ce moment : le lecteur du téléphone ou la musique du PC. */
public enum MusicSource {
    PLAYER, PC;

    /** Dernier choix explicite (morceau lancé dans la bibliothèque, ou commande de la musique du PC). */
    public static MusicSource chosen = PLAYER;

    public static MusicSource current() {
        Player p = Player.get();
        PcMedia.State pc = PcMedia.get().state();
        if (p.track() != null && p.playing()) return PLAYER;
        if (pc != null && pc.playing()) return PC;
        if (chosen == PC && pc != null) return PC;
        return p.track() != null ? PLAYER : pc != null ? PC : chosen;
    }
}
