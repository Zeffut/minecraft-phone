package fr.zeffut.mcphone.client;
import static fr.zeffut.mcphone.client.ui.I18n.tr;

import fr.zeffut.mcphone.client.data.PhoneData;
import fr.zeffut.mcphone.client.net.PhoneNet;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.layouts.GridLayout;
import net.minecraft.client.gui.layouts.HeaderAndFooterLayout;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.controls.KeyBindsScreen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.util.function.Consumer;
import java.util.function.DoubleFunction;

/** Réglages du mod (Mod Menu) : affichage en main, partage, sons, relais. */
public final class PhoneConfigScreen extends Screen {
    private static final int W = 150;
    private final Screen parent;
    private final HeaderAndFooterLayout layout = new HeaderAndFooterLayout(this, 33, 33);
    private EditBox relay;
    private final String relayBefore;

    public PhoneConfigScreen(Screen parent) {
        super(Component.literal(tr("Téléphone — réglages")));
        this.parent = parent;
        this.relayBefore = s().relay == null ? "" : s().relay;
    }

    private static PhoneData.Settings s() { return PhoneData.get().settings; }

    @Override
    protected void init() {
        layout.addTitleHeader(title, font);
        GridLayout grid = new GridLayout().columnSpacing(8).rowSpacing(4);
        GridLayout.RowHelper rows = grid.createRowHelper(2);

        rows.addChild(toggle(tr("Visible par les autres"), s().showToOthers,
                tr("Les joueurs du même serveur qui ont le mod voient ton téléphone dans ta main."), v -> s().showToOthers = v));
        rows.addChild(toggle(tr("Tactile dans le chat"), s().chatTouch,
                tr("Chat ouvert : clique et glisse directement sur le téléphone, même en petit."), v -> s().chatTouch = v));
        rows.addChild(toggle(tr("Sons des touches"), s().clickSounds, null, v -> s().clickSounds = v));
        rows.addChild(toggle(tr("Notifications"), s().notifications, null, v -> s().notifications = v));
        rows.addChild(toggle(tr("Mode sombre"), s().dark, null, v -> s().dark = v));
        rows.addChild(toggle(tr("Heure réelle"), s().realTime, tr("Désactivé : l'horloge suit l'heure du jeu."), v -> s().realTime = v));
        rows.addChild(toggle(tr("Île à l'écran"), s().overlay,
                tr("Téléphone rangé : appel, appel vidéo ou musique en cours restent affichés. Chat ouvert, fais-la glisser pour la déplacer."),
                v -> s().overlay = v));
        rows.addChild(Button.builder(Component.literal(tr("Recentrer l'île")), b -> { s().overlayX = 0.5f; s().overlayY = 0.015f; }).width(W).build());
        rows.addChild(wide(toggle(tr("Appels directs (meilleure qualité)"), s().directCalls,
                tr("Appels audio et vidéo en pair-à-pair avec tes contacts : image et son bien meilleurs, moins de latence.") + " "
                        + tr("Ton contact voit ton adresse IP. Si la connexion directe échoue, l'appel passe par le relais."),
                v -> s().directCalls = v)), 2);
        if (!fr.zeffut.mcphone.update.UpdateManager.storeBuild()) {
            rows.addChild(wide(toggle(tr("Mise à jour automatique"), s().autoUpdate,
                    tr("Au démarrage, télécharge la dernière version du mod (GitHub) et l'installe quand tu fermes le jeu."),
                    v -> { s().autoUpdate = v; if (v) fr.zeffut.mcphone.update.UpdateManager.check(); })), 2);
            rows.addChild(new StringWidget(W * 2 + 8, 12, Component.literal(fr.zeffut.mcphone.update.UpdateManager.describe()), font), 2);
        }

        rows.addChild(slider(tr("Taille en main"), (s().handScale - 0.7) / 0.6, v -> s().handScale = (float) (0.7 + v * 0.6),
                v -> Math.round((0.7 + v * 0.6) * 100) + " %"));
        rows.addChild(slider(tr("Volume musique"), s().musicVolume, v -> s().musicVolume = (float) v,
                v -> Math.round(v * 100) + " %"));
        rows.addChild(slider(tr("Position horizontale"), (s().handX + 0.1) / 0.2, v -> s().handX = (float) (v * 0.2 - 0.1),
                v -> String.format("%+d", Math.round((v * 0.2 - 0.1) * 100))));
        rows.addChild(slider(tr("Position verticale"), (s().handY + 0.1) / 0.2, v -> s().handY = (float) (v * 0.2 - 0.1),
                v -> String.format("%+d", Math.round((v * 0.2 - 0.1) * 100))));

        rows.addChild(new StringWidget(W * 2 + 8, 12, Component.literal(tr("Adresse du relais en ligne (vide = relais officiel)")), font), 2);
        relay = new EditBox(font, W * 2 + 8, 20, Component.literal(tr("Relais")));
        relay.setMaxLength(200);
        relay.setValue(relayBefore);
        relay.setHint(Component.literal(PhoneNet.DEFAULT_RELAY));
        rows.addChild(relay, 2);

        rows.addChild(Button.builder(Component.literal(tr("Touches…")),
                b -> minecraft.gui.setScreen(new KeyBindsScreen(this, minecraft.options))).width(W).build());
        rows.addChild(Button.builder(Component.literal(tr("Réinitialiser")), b -> {
            PhoneData.Settings d = new PhoneData.Settings();
            PhoneData.Settings cur = s();
            cur.showToOthers = d.showToOthers;
            cur.chatTouch = d.chatTouch;
            cur.overlay = d.overlay;
            cur.overlayX = d.overlayX;
            cur.overlayY = d.overlayY;
            cur.directCalls = d.directCalls;
            cur.autoUpdate = d.autoUpdate;
            cur.clickSounds = d.clickSounds;
            cur.notifications = d.notifications;
            cur.dark = d.dark;
            cur.realTime = d.realTime;
            cur.handScale = d.handScale;
            cur.handX = d.handX;
            cur.handY = d.handY;
            cur.musicVolume = d.musicVolume;
            cur.relay = "";
            rebuildWidgets();
        }).width(W).tooltip(Tooltip.create(Component.literal(tr("Remet les réglages ci-dessus par défaut (tes données sont conservées).")))).build());

        layout.addToContents(grid);
        layout.addToFooter(Button.builder(CommonComponents.GUI_DONE, b -> onClose()).width(200).build());
        layout.visitWidgets(this::addRenderableWidget);
        repositionElements();
    }

    @Override
    protected void repositionElements() {
        layout.arrangeElements();
    }

    private static <T extends net.minecraft.client.gui.components.AbstractWidget> T wide(T w) {
        w.setWidth(W * 2 + 8);
        return w;
    }

    private CycleButton<Boolean> toggle(String label, boolean value, String tip, Consumer<Boolean> set) {
        CycleButton.Builder<Boolean> b = CycleButton.onOffBuilder(value);
        if (tip != null) b = b.withTooltip(v -> Tooltip.create(Component.literal(tip)));
        CycleButton<Boolean> btn = b.create(Component.literal(label), (button, v) -> { set.accept(v); PhoneData.save(); });
        btn.setWidth(W);
        return btn;
    }

    private AbstractSliderButton slider(String label, double initial, java.util.function.DoubleConsumer set, DoubleFunction<String> fmt) {
        double v0 = Math.max(0, Math.min(1, initial));
        return new AbstractSliderButton(0, 0, W, 20, Component.literal(label + " : " + fmt.apply(v0)), v0) {
            @Override protected void updateMessage() { setMessage(Component.literal(label + " : " + fmt.apply(value))); }

            @Override protected void applyValue() { set.accept(value); }
        };
    }

    @Override
    public void onClose() {
        String r = relay == null ? relayBefore : relay.getValue().trim();
        s().relay = r;
        PhoneData.save();
        if (!r.equals(relayBefore)) {
            PhoneNet.disconnect();
            PhoneNet.retry();
        }
        minecraft.gui.setScreen(parent);
    }
}
