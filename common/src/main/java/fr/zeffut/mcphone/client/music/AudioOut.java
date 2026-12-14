package fr.zeffut.mcphone.client.music;

import fr.zeffut.mcphone.PhoneMod;
import net.minecraft.client.Minecraft;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.Mixer;
import javax.sound.sampled.SourceDataLine;
import java.util.Locale;

/**
 * Sortie son du téléphone sur le MÊME périphérique que le jeu : si le joueur a choisi un casque précis dans
 * Options › Musique et sons › Périphérique, Java Sound enverrait sinon le son sur la sortie par défaut de Windows.
 */
public final class AudioOut {
    private static final String PREFIX = "OpenAL Soft on ";
    private static volatile String warnedFor;

    private AudioOut() {}

    /** Ligne de sortie (non ouverte) pour ce format, sur le périphérique choisi dans les options du jeu si possible. */
    public static SourceDataLine line(AudioFormat fmt) throws LineUnavailableException {
        String dev = gameDevice();
        if (dev != null) {
            DataLine.Info info = new DataLine.Info(SourceDataLine.class, fmt);
            Mixer.Info best = null;
            String want = norm(dev);
            for (Mixer.Info mi : AudioSystem.getMixerInfo()) {
                String name = norm(mi.getName());
                if (name.isEmpty() || !(name.equals(want) || name.startsWith(want) || want.startsWith(name) && name.length() >= 8)) continue;
                try {
                    if (!AudioSystem.getMixer(mi).isLineSupported(info)) continue;
                } catch (Exception e) { continue; }
                if (best == null || name.equals(want)) best = mi;
            }
            if (best != null) {
                try { return (SourceDataLine) AudioSystem.getMixer(best).getLine(info); }
                catch (Exception e) { PhoneMod.LOG.info("Périphérique son « {} » indisponible : {}", best.getName(), e.toString()); }
            } else if (!dev.equals(warnedFor)) {
                warnedFor = dev;
                PhoneMod.LOG.info("Périphérique son du jeu « {} » introuvable pour Java Sound : sortie par défaut", dev);
            }
        }
        return AudioSystem.getSourceDataLine(fmt);
    }

    private static String gameDevice() {
        try {
            String d = Minecraft.getInstance().options.soundDevice().get();
            if (d == null || d.isBlank()) return null;
            return d.startsWith(PREFIX) ? d.substring(PREFIX.length()) : d;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String norm(String s) { return s == null ? "" : s.trim().toLowerCase(Locale.ROOT); }
}
