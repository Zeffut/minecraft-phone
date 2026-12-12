package fr.zeffut.mcphone.client.net;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/**
 * Simple Voice Chat (optionnel) : si le joueur est muet ou a désactivé le chat vocal dans SVC,
 * le micro du téléphone est coupé aussi. Accès par réflexion : aucune dépendance au mod.
 */
public final class SvcBridge {
    private static boolean checked, present;
    private static Method getInstance, getStateManager, isMuted, isDisabled;
    private static long lastCheck;
    private static volatile boolean muted;

    private SvcBridge() {}

    /** Muet dans Simple Voice Chat (mis en cache ~0,3 s ; sûr depuis n'importe quel thread). */
    public static boolean muted() {
        long now = System.currentTimeMillis();
        if (now - lastCheck > 300) {
            lastCheck = now;
            muted = query();
        }
        return muted;
    }

    private static synchronized boolean query() {
        try {
            if (!checked) {
                checked = true;
                Class<?> cm = Class.forName("de.maxhenkel.voicechat.voice.client.ClientManager");
                getStateManager = cm.getMethod("getPlayerStateManager");
                if (!Modifier.isStatic(getStateManager.getModifiers())) getInstance = cm.getMethod("getInstance");
                Class<?> sm = getStateManager.getReturnType();
                isMuted = sm.getMethod("isMuted");
                isDisabled = sm.getMethod("isDisabled");
                present = true;
            }
            if (!present) return false;
            Object owner = getInstance == null ? null : getInstance.invoke(null);
            Object sm = getStateManager.invoke(owner);
            if (sm == null) return false;
            return (Boolean) isMuted.invoke(sm) || (Boolean) isDisabled.invoke(sm);
        } catch (Throwable t) {
            present = false;
            return false;
        }
    }
}
