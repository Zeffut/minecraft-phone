package fr.zeffut.mcphone.client;

import static fr.zeffut.mcphone.client.ui.I18n.N_;

import fr.zeffut.mcphone.client.data.PhoneData;
import fr.zeffut.mcphone.client.ui.PhoneOS;
import net.minecraft.client.Minecraft;
import net.minecraft.core.Holder;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Sonneries et sons de message du téléphone : petites mélodies originales jouées avec les sons de bloc musical.
 * Une note = {délai en ms depuis le début, instrument, demi-ton 0..24 (12 = hauteur normale), volume en %}.
 */
public final class Tones {
    private Tones() {}

    public record Tone(String name, int length, int[][] notes) {}

    private static final Holder<SoundEvent>[] INSTR = instruments();

    @SuppressWarnings("unchecked")
    private static Holder<SoundEvent>[] instruments() {
        return new Holder[]{SoundEvents.NOTE_BLOCK_CHIME, SoundEvents.NOTE_BLOCK_BELL, SoundEvents.NOTE_BLOCK_XYLOPHONE,
                SoundEvents.NOTE_BLOCK_BIT, SoundEvents.NOTE_BLOCK_PLING, SoundEvents.NOTE_BLOCK_GUITAR, SoundEvents.NOTE_BLOCK_FLUTE,
                SoundEvents.NOTE_BLOCK_HARP, SoundEvents.NOTE_BLOCK_IRON_XYLOPHONE, SoundEvents.NOTE_BLOCK_COW_BELL};
    }

    private static final int CHIME = 0, BELL = 1, XYLO = 2, BIT = 3, PLING = 4, GUITAR = 5, FLUTE = 6, HARP = 7, IRON = 8, COW = 9;

    /** Sonneries (jouées en boucle pendant un appel entrant ; length = durée d'un tour, silence compris). */
    public static final Tone[] RINGTONES = {
            new Tone(N_("Classique"), 1600, new int[][]{{0, CHIME, 18, 70}, {50, CHIME, 21, 70}}),
            new Tone(N_("Cristal"), 1700, new int[][]{{0, BELL, 12, 60}, {130, BELL, 16, 60}, {260, BELL, 19, 60}, {390, BELL, 24, 65}}),
            new Tone(N_("Marimba"), 1500, new int[][]{{0, XYLO, 7, 70}, {120, XYLO, 12, 70}, {240, XYLO, 7, 70}, {360, XYLO, 14, 70}, {540, XYLO, 12, 75}}),
            new Tone(N_("Rétro"), 1500, new int[][]{{0, BIT, 12, 45}, {110, BIT, 12, 45}, {220, BIT, 19, 45}, {330, BIT, 19, 45}, {440, BIT, 17, 45}, {600, BIT, 16, 45}}),
            new Tone(N_("Gouttes"), 1800, new int[][]{{0, PLING, 19, 45}, {170, PLING, 16, 45}, {340, PLING, 12, 45}, {510, PLING, 16, 45}, {680, PLING, 24, 40}}),
            new Tone(N_("Guitare"), 1800, new int[][]{{0, GUITAR, 7, 75}, {90, GUITAR, 11, 75}, {180, GUITAR, 14, 75}, {270, GUITAR, 19, 75}, {600, GUITAR, 14, 70}, {690, GUITAR, 19, 75}}),
            new Tone(N_("Flûte"), 2000, new int[][]{{0, FLUTE, 12, 75}, {200, FLUTE, 14, 75}, {400, FLUTE, 16, 75}, {600, FLUTE, 19, 75}, {900, FLUTE, 16, 75}}),
            new Tone(N_("Harpe"), 1800, new int[][]{{0, HARP, 5, 65}, {80, HARP, 9, 65}, {160, HARP, 12, 65}, {240, HARP, 17, 65}, {320, HARP, 21, 65}, {400, HARP, 24, 65}}),
    };

    /** Sons de message (une seule fois). */
    public static final Tone[] MESSAGE_TONES = {
            new Tone(N_("Note"), 300, new int[][]{{0, CHIME, 20, 60}}),
            new Tone(N_("Bulle"), 300, new int[][]{{0, BIT, 19, 40}, {70, BIT, 24, 40}}),
            new Tone(N_("Clochette"), 400, new int[][]{{0, BELL, 24, 55}, {90, BELL, 19, 45}}),
            new Tone(N_("Pop"), 300, new int[][]{{0, COW, 14, 55}}),
            new Tone(N_("Éclat"), 400, new int[][]{{0, IRON, 16, 55}, {80, IRON, 23, 55}}),
            new Tone(N_("Aucun"), 0, new int[0][]),
    };

    private static final ScheduledExecutorService EXEC = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "mcphone-tones");
        t.setDaemon(true);
        return t;
    });

    public static Tone ringtone() { return RINGTONES[Math.floorMod(PhoneData.get().settings.ringtone, RINGTONES.length)]; }

    public static Tone messageTone() { return MESSAGE_TONES[Math.floorMod(PhoneData.get().settings.messageTone, MESSAGE_TONES.length)]; }

    /** Joue une mélodie (appelé sur le thread du jeu ; les notes suivantes sont planifiées). */
    public static void play(Tone t, float volume) {
        for (int[] n : t.notes()) {
            Runnable r = () -> PhoneOS.playSound(INSTR[n[1]].value(), (float) Math.pow(2, (n[2] - 12) / 12.0), volume * n[3] / 100f);
            if (n[0] == 0) r.run();
            else EXEC.schedule(() -> Minecraft.getInstance().execute(r), n[0], TimeUnit.MILLISECONDS);
        }
    }
}
