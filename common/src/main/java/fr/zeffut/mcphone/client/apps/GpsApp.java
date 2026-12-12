package fr.zeffut.mcphone.client.apps;
import static fr.zeffut.mcphone.client.ui.I18n.trn;
import static fr.zeffut.mcphone.client.ui.I18n.tr;
import static fr.zeffut.mcphone.client.ui.I18n.N_;

import fr.zeffut.mcphone.client.data.PhoneData;
import fr.zeffut.mcphone.client.ui.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.MapColor;

import java.awt.*;
import fr.zeffut.mcphone.client.ui.TextField;
import java.awt.geom.AffineTransform;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.util.List;

/** GPS : carte du terrain autour du joueur (vue du dessus), coordonnées, biome et repères enregistrés. */
public final class GpsApp extends App {
    private static final int MAP_PX = 128;
    private static final int[] ZOOMS = {32, 64, 128};
    private int zoom = 1;
    private final BufferedImage map = new BufferedImage(MAP_PX, MAP_PX, BufferedImage.TYPE_INT_ARGB);
    private int mapTick;
    private int mapCx, mapCz, mapRadius;
    private String place = tr("Position inconnue"), coords = "";
    private final TextField nameField = new TextField(false);
    private boolean adding;

    public GpsApp() {
        super("gps", N_("GPS"));
        nameField.placeholder = N_("Nom du repère");
        nameField.maxLength = 24;
        nameField.onSubmit = s -> addWaypoint();
    }

    public String placeName() { return place; }

    public String coordsLine() { return coords; }

    @Override
    public void onOpen() { adding = false; mapTick = 0; }

    @Override
    public boolean back() {
        if (adding) { adding = false; PhoneOS.get().focus = null; return true; }
        return false;
    }

    @Override
    public void tick() {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer p = mc.player;
        ClientLevel level = mc.level;
        if (p == null || level == null) { place = tr("Position inconnue"); coords = ""; return; }
        BlockPos pos = p.blockPosition();
        if (level.dimension() == Level.NETHER) place = tr("Nether · pas de signal");
        else {
            place = level.getBiome(pos).unwrapKey()
                    .map(k -> Component.translatable("biome." + k.identifier().getNamespace() + "." + k.identifier().getPath()).getString())
                    .orElse(tr("Inconnu"));
        }
        coords = "X " + pos.getX() + " · Y " + pos.getY() + " · Z " + pos.getZ();
        if (PhoneOS.get().current() == this && --mapTick <= 0) {
            mapTick = 10;
            buildMap(level, p);
        }
    }

    private void buildMap(ClientLevel level, LocalPlayer p) {
        int radius = ZOOMS[zoom];
        mapCx = p.getBlockX(); mapCz = p.getBlockZ(); mapRadius = radius;
        boolean nether = level.dimension() == Level.NETHER;
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        double step = radius * 2.0 / MAP_PX;
        int[] heights = new int[MAP_PX + 1];
        for (int px = 0; px < MAP_PX; px++) {
            int x = mapCx - radius + (int) Math.floor(px * step);
            heights[px] = surface(level, x, mapCz - radius - 1, m);
        }
        for (int pz = 0; pz < MAP_PX; pz++) {
            int z = mapCz - radius + (int) Math.floor(pz * step);
            for (int px = 0; px < MAP_PX; px++) {
                int x = mapCx - radius + (int) Math.floor(px * step);
                int argb;
                if (nether || !level.hasChunk(x >> 4, z >> 4)) {
                    argb = 0xFF2C2C2E;
                    heights[px] = Integer.MIN_VALUE;
                } else {
                    int h = surface(level, x, z, m);
                    m.set(x, h, z);
                    BlockState state = level.getBlockState(m);
                    MapColor color = state.getMapColor(level, m);
                    MapColor.Brightness b;
                    if (color == MapColor.WATER) {
                        int depth = 0;
                        while (depth < 12 && level.getBlockState(m.move(0, -1, 0)).getMapColor(level, m) == MapColor.WATER) depth++;
                        b = depth > 6 ? MapColor.Brightness.LOW : depth > 2 ? MapColor.Brightness.NORMAL : MapColor.Brightness.HIGH;
                    } else {
                        int north = heights[px];
                        b = north == Integer.MIN_VALUE || h == north ? MapColor.Brightness.NORMAL
                                : h > north ? MapColor.Brightness.HIGH : MapColor.Brightness.LOW;
                    }
                    int abgr = color == MapColor.NONE ? 0xFF000000 : color.calculateARGBColor(b);
                    argb = abgr | 0xFF000000;
                    heights[px] = h;
                }
                map.setRGB(px, pz, argb);
            }
        }
    }

    private static int surface(ClientLevel level, int x, int z, BlockPos.MutableBlockPos m) {
        return level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1;
    }

    @Override
    public void render(Graphics2D g, Ctx ctx) {
        Ui.fill(g, Ui.bg(), 0, 0, Ui.W, Ui.H, 0);
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer p = mc.player;
        // Carte
        double mx = 0, my = 0, ms = Ui.W, mh = 330;
        Ui.fill(g, new Color(0x2C2C2E), mx, my, ms, mh, 0);
        Shape clip = g.getClip();
        g.clip(new Rectangle.Double(mx, my, ms, mh));
        double scale = mh / MAP_PX * 1.0;
        double size = Math.max(ms, mh);
        double ox = mx + (ms - size) / 2, oy = my + (mh - size) / 2;
        if (mapRadius > 0) {
            Object old = g.getRenderingHint(RenderingHints.KEY_INTERPOLATION);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
            Ui.drawImage(g, map, ox, oy, size, size);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, old);
        }
        double pxPerBlock = mapRadius > 0 ? size / (mapRadius * 2.0) : 1;
        double ccx = ox + size / 2, ccz = oy + size / 2;
        // Repères visibles sur la carte
        if (p != null) {
            for (PhoneData.Waypoint w : PhoneData.get().currentWaypoints()) {
                if (!w.dimension.equals(dimId())) continue;
                double wx = ccx + (w.x + 0.5 - mapCx) * pxPerBlock, wz = ccz + (w.z + 0.5 - mapCz) * pxPerBlock;
                wx = Math.max(mx + 10, Math.min(mx + ms - 10, wx));
                wz = Math.max(my + 60, Math.min(my + mh - 10, wz));
                Ui.circle(g, Color.WHITE, wx, wz, 7);
                Ui.circle(g, Ui.colorFor(w.name), wx, wz, 5.5);
            }
            // Flèche du joueur (décalée si le joueur a bougé depuis le dernier calcul)
            double ax = ccx + (p.getX() - mapCx - 0.5) * pxPerBlock, az = ccz + (p.getZ() - mapCz - 0.5) * pxPerBlock;
            AffineTransform t = g.getTransform();
            g.translate(ax, az);
            g.rotate(Math.toRadians(p.getYRot() + 180));
            Path2D arrow = new Path2D.Double();
            arrow.moveTo(0, -11); arrow.lineTo(8, 9); arrow.lineTo(0, 4); arrow.lineTo(-8, 9); arrow.closePath();
            g.setColor(Color.WHITE);
            g.setStroke(new BasicStroke(3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.draw(arrow);
            g.setColor(Ui.ACCENT);
            g.fill(arrow);
            g.setTransform(t);
        }
        g.setClip(clip);
        // Boussole + zoom
        Ui.fill(g, Ui.alpha(Ui.card(), 0.92), Ui.W - 48, 52, 36, 76, 10);
        Ui.text(g, "+", Ui.W - 30, 77, Ui.font(400, 22), Ui.text(), Ui.Align.CENTER);
        Ui.text(g, "−", Ui.W - 30, 115, Ui.font(400, 22), Ui.text(), Ui.Align.CENTER);
        Ui.fill(g, Ui.separator(), Ui.W - 44, 90, 28, 0.7, 0);
        ctx.button(Ui.W - 48, 52, 36, 38, () -> { zoom = Math.max(0, zoom - 1); mapTick = 0; });
        ctx.button(Ui.W - 48, 90, 36, 38, () -> { zoom = Math.min(ZOOMS.length - 1, zoom + 1); mapTick = 0; });
        Ui.fill(g, Ui.alpha(Ui.card(), 0.92), 12, 52, 36, 36, 18);
        Ui.text(g, "N", 30, 75, Ui.font(700, 13), Ui.RED, Ui.Align.CENTER);

        // Panneau du bas
        double y = mh - 18;
        Ui.fill(g, Ui.bg(), 0, y, Ui.W, Ui.H - y, 18);
        Ui.fill(g, Ui.separator(), Ui.W / 2.0 - 18, y + 6, 36, 4, 2);
        Ui.text(g, Ui.ellipsize(g, place, Ui.font(700, 20), Ui.W - 40), 16, y + 38, Ui.font(700, 20), Ui.text());
        Ui.text(g, coords + (p != null ? "  ·  " + facing(p.getYRot()) : ""), 16, y + 58, Ui.font(400, 12), Ui.text2());

        y += 72;
        if (adding) {
            Ui.fill(g, Ui.card(), 12, y, Ui.W - 24, 40, 10);
            nameField.draw(g, ctx, 24, y + 12, Ui.W - 110, 20, Ui.font(400, 14), Ui.text());
            pill(g, ctx, tr("Ajouter"), Ui.W - 86, y + 6, 66, 28, Ui.ACCENT, Color.WHITE, this::addWaypoint);
            y += 50;
        } else {
            Ui.text(g, tr("REPÈRES"), 18, y + 10, Ui.font(400, 11), Ui.text2());
            Ui.glyph(g, "plus", Ui.ACCENT, Ui.W - 34, y - 4, 18);
            Ui.text(g, tr("Ici"), Ui.W - 40, y + 10, Ui.font(600, 12), Ui.ACCENT, Ui.Align.RIGHT);
            ctx.button(Ui.W - 80, y - 10, 80, 30, () -> {
                adding = true;
                nameField.set(tr("Repère %d", PhoneData.get().currentWaypoints().size() + 1));
                nameField.focus();
            });
            y += 18;
        }
        List<PhoneData.Waypoint> wps = PhoneData.get().currentWaypoints();
        if (wps.isEmpty()) {
            Ui.text(g, tr("Touche « + Ici » pour enregistrer ta position."), 18, y + 24, Ui.font(400, 12), Ui.text2());
            return;
        }
        Shape c2 = g.getClip();
        g.clip(new Rectangle.Double(0, y, Ui.W, Ui.H - y - 14));
        g.translate(0, -scroll.offset());
        Ui.fill(g, Ui.card(), 12, y, Ui.W - 24, wps.size() * 46, 12);
        for (int i = 0; i < wps.size(); i++) {
            PhoneData.Waypoint w = wps.get(i);
            double ry = y + i * 46;
            Ui.circle(g, Ui.colorFor(w.name), 32, ry + 23, 10);
            Ui.glyph(g, "pin", Color.WHITE, 25, ry + 16, 14);
            Ui.text(g, Ui.ellipsize(g, w.name, Ui.font(600, 14), 140), 52, ry + 21, Ui.font(600, 14), Ui.text());
            String sub;
            if (p != null && w.dimension.equals(dimId())) {
                double dx = w.x + 0.5 - p.getX(), dz = w.z + 0.5 - p.getZ();
                int dist = (int) Math.round(Math.sqrt(dx * dx + dz * dz));
                sub = trn(dist, "%d bloc", "%d blocs") + "  ·  " + w.x + ", " + w.y + ", " + w.z;
                // Flèche de direction relative au regard du joueur.
                double ang = Math.atan2(dz, dx) - Math.toRadians(p.getYRot() + 90);
                AffineTransform t = g.getTransform();
                g.translate(Ui.W - 74, ry + 23);
                g.rotate(ang);
                Ui.drawImage(g, Ui.glyph("arrow", Ui.ACCENT), -8, -8, 16, 16);
                g.setTransform(t);
            } else sub = tr("Autre dimension");
            Ui.text(g, sub, 52, ry + 37, Ui.font(400, 11), Ui.text2());
            Ui.glyph(g, "trash", Ui.RED, Ui.W - 46, ry + 14, 18);
            ctx.button(Ui.W - 56, ry, 44, 46, () -> { wps.remove(w); PhoneData.save(); });
            if (i < wps.size() - 1) Ui.fill(g, Ui.separator(), 52, ry + 45.5, Ui.W - 64, 0.7, 0);
        }
        g.translate(0, scroll.offset());
        g.setClip(c2);
        scroll.setMax(wps.size() * 46 + 20, Ui.H - y - 14);
    }

    private void addWaypoint() {
        LocalPlayer p = Minecraft.getInstance().player;
        if (p == null) return;
        String name = nameField.text.isBlank() ? tr("Repère") : nameField.text.strip();
        PhoneData.get().currentWaypoints().add(new PhoneData.Waypoint(name, p.getBlockX(), p.getBlockY(), p.getBlockZ(), dimId()));
        PhoneData.save();
        adding = false;
        PhoneOS.get().focus = null;
    }

    private static String dimId() {
        ClientLevel l = Minecraft.getInstance().level;
        return l == null ? "" : l.dimension().identifier().toString();
    }

    private static String facing(float yaw) {
        String[] d = {tr("Sud"), tr("Sud-Ouest"), tr("Ouest"), tr("Nord-Ouest"), tr("Nord"), tr("Nord-Est"), tr("Est"), tr("Sud-Est")};
        return d[Math.floorMod(Math.round(yaw / 45f), 8)];
    }
}
