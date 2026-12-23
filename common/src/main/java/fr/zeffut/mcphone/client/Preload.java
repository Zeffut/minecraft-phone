package fr.zeffut.mcphone.client;

import fr.zeffut.mcphone.PhoneMod;
import fr.zeffut.mcphone.client.ui.PhoneOS;
import net.minecraft.client.Minecraft;

/**
 * Prépare le téléphone pendant l'arrivée sur le menu principal, pour que la première ouverture en jeu soit aussi
 * fluide que les suivantes. Sans ça, la première image du téléphone chargeait tout d'un coup (moteur de polices
 * de Java, polices, fond d'écran, icônes) et figeait le jeu.
 *
 * 1. Fil en arrière-plan : lecture des fichiers et démarrage du moteur de dessin (rien n'attend).
 * 2. Thread de rendu, une fois le fil terminé : première image de l'écran et textures de la carte graphique.
 *
 * 3. Premier monde rejoint : un dessin invisible du téléphone (voir {@link PhoneRenderer#warmUp}).
 *
 * Si le téléphone est ouvert avant la fin, il se charge simplement lui-même, comme avant.
 */
public final class Preload {
    private static Thread loader;
    private static boolean done;

    private Preload() {}

    /** L'écran du téléphone et ses textures sont prêts. */
    static boolean done() { return done; }

    /** À chaque tick client (aussi dans les menus). */
    public static void tick(Minecraft mc) {
        if (done || !mc.isGameLoadFinished()) return; // ressources du jeu pas encore prêtes
        if (loader == null) {
            PhoneOS os = PhoneOS.get(); // créé ici, sur le thread de rendu
            loader = new Thread(() -> {
                try { os.preload(); }
                catch (Throwable t) { PhoneMod.LOG.debug("Préchargement du téléphone incomplet : {}", t.toString()); }
            }, "mcphone-preload");
            loader.setDaemon(true);
            loader.setPriority(Thread.MIN_PRIORITY);
            loader.start();
            return;
        }
        if (loader.isAlive()) return;
        done = true;
        long t0 = System.nanoTime();
        PhoneOS.get().texture();
        mc.getTextureManager().getTexture(PhoneRenderer.TEXTURE);
        PhoneMod.LOG.info("Téléphone préchargé ({} ms sur le thread de rendu)", (System.nanoTime() - t0) / 1_000_000);
    }
}
