package fr.zeffut.mcphone.test;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.InputConstants;
import fr.zeffut.mcphone.client.PhoneKeys;
import fr.zeffut.mcphone.client.PhoneState;
import fr.zeffut.mcphone.client.Selfie;
import fr.zeffut.mcphone.client.apps.MessagesApp;
import fr.zeffut.mcphone.client.apps.MusicApp;
import fr.zeffut.mcphone.client.apps.SettingsApp;
import fr.zeffut.mcphone.client.data.PhoneData;
import fr.zeffut.mcphone.client.data.Photos;
import fr.zeffut.mcphone.client.music.Library;
import fr.zeffut.mcphone.client.music.Party;
import fr.zeffut.mcphone.client.music.Player;
import fr.zeffut.mcphone.client.music.Track;
import fr.zeffut.mcphone.client.net.Calls;
import fr.zeffut.mcphone.client.net.Online;
import fr.zeffut.mcphone.client.net.PhoneNet;
import fr.zeffut.mcphone.client.net.SkinHeads;
import fr.zeffut.mcphone.client.ui.App;
import fr.zeffut.mcphone.client.ui.PhoneOS;
import fr.zeffut.mcphone.client.PhoneProjection;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.minecraft.client.CameraType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;

import java.awt.image.BufferedImage;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Captures pour la page Modrinth (MCPHONE_ONLY=showcase, lancé par tools/showcase/run.sh).
 * Rôle A (MCPHONE_SC_ROLE=A) : le joueur filmé, 1920x1080, amis = bots du relais local + le client B.
 * Rôle B : un second VRAI client (« Steve ») qui répond au FaceTime.
 */
public class PhoneShowcaseTest implements FabricClientGameTest {
    static final int W = Integer.parseInt(System.getenv().getOrDefault("MCPHONE_SC_W", "1920"));
    static final int H = Integer.parseInt(System.getenv().getOrDefault("MCPHONE_SC_H", "1080"));
    static final Path SC = Path.of(System.getenv().getOrDefault("SC", "/tmp/sc"));
    static final String ROLE = System.getenv().getOrDefault("MCPHONE_SC_ROLE", "A");
    static int cmdN = 0;
    static Map<String, String[]> bots = new HashMap<>(); // nom -> {uuid, numéro}

    // ---------------------------------------------------------------- outils

    static void log(String s) { System.out.println("[mcphone-sc " + ROLE + "] " + s); }

    /** Capture du jeu (1920x1080) + écran du téléphone seul (560x1194). */
    static void shot(ClientGameTestContext ctx, String name) {
        ctx.waitTick();
        ctx.takeScreenshot(TestScreenshotOptions.of(name).withSize(W, H).disableCounterPrefix());
        ctx.runOnClient(mc -> {
            BufferedImage img = PhoneOS.get().snapshot();
            if (img == null || !PhoneState.isVisible()) return;
            try {
                Path dir = mc.gameDirectory.toPath().resolve("screenshots").resolve("ecran");
                Files.createDirectories(dir);
                javax.imageio.ImageIO.write(img, "png", dir.resolve(name + ".png").toFile());
            } catch (Exception e) { throw new RuntimeException(e); }
        });
        log("capture " + name);
    }

    static void mark(String name, String v) {
        try { Files.createDirectories(SC); Files.writeString(SC.resolve(name + ".tmp"), v); Files.move(SC.resolve(name + ".tmp"), SC.resolve(name), java.nio.file.StandardCopyOption.ATOMIC_MOVE); }
        catch (Exception e) { throw new AssertionError(e); }
    }

    static String await(ClientGameTestContext ctx, String name, int ticks) {
        ctx.waitFor(mc -> Files.exists(SC.resolve(name)), ticks);
        try { return Files.readString(SC.resolve(name)).trim(); } catch (Exception e) { throw new AssertionError(e); }
    }

    /** Ordre à un bot du relais : il envoie {@code msg} tel quel. */
    static void bot(String name, Map<String, Object> msg) { bot(name, msg, null); }

    static void bot(String name, Map<String, Object> msg, Path media) {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("bot", name);
        c.put("msg", msg);
        if (media != null) c.put("media", media.toString());
        mark(String.format("cmd-%04d.json", cmdN++), new Gson().toJson(c));
    }

    static String num(String bot) { return bots.get(bot)[1]; }

    static void set(Object o, String field, Object v) {
        try {
            Class<?> c = o.getClass();
            Field f = null;
            while (c != null && f == null) { try { f = c.getDeclaredField(field); } catch (NoSuchFieldException e) { c = c.getSuperclass(); } }
            if (f == null) throw new NoSuchFieldException(field);
            f.setAccessible(true);
            if (f.getType().isEnum() && v instanceof String s) { for (Object k : f.getType().getEnumConstants()) if (k.toString().equals(s)) v = k; }
            f.set(o, v);
            if (o instanceof App) { Field sf = App.class.getDeclaredField("scroll"); sf.setAccessible(true); ((fr.zeffut.mcphone.client.ui.Scroller) sf.get(o)).reset(); }
        } catch (Exception e) { throw new AssertionError(e); }
    }

    static void open(ClientGameTestContext ctx, String app) {
        ctx.runOnClient(mc -> { PhoneOS.get().home(); });
        ctx.waitTicks(10);
        ctx.runOnClient(mc -> PhoneOS.get().open(app));
        ctx.waitTicks(16);
    }

    static void zoom(ClientGameTestContext ctx, boolean on) {
        ctx.runOnClient(mc -> PhoneState.setFocused(on));
        ctx.waitTicks(14);
    }

    static void cursor(ClientGameTestContext ctx, double px, double py) {
        double[] n = ctx.computeOnClient(mc -> PhoneProjection.toWindow(px, py));
        int[] size = ctx.computeOnClient(mc -> new int[]{mc.getWindow().getScreenWidth(), mc.getWindow().getScreenHeight()});
        ctx.getInput().setCursorPos(n[0] * size[0], n[1] * size[1]);
    }

    static void drag(ClientGameTestContext ctx, double x0, double y0, double x1, double y1, int steps, int hold, boolean release) {
        cursor(ctx, x0, y0);
        ctx.waitTick();
        ctx.getInput().holdMouse(InputConstants.MOUSE_BUTTON_LEFT);
        ctx.waitTick();
        for (int i = 1; i <= steps; i++) { cursor(ctx, x0 + (x1 - x0) * i / steps, y0 + (y1 - y0) * i / steps); ctx.waitTick(); }
        if (hold > 0) ctx.waitTicks(hold);
        if (release) { ctx.getInput().releaseMouse(InputConstants.MOUSE_BUTTON_LEFT); ctx.waitTicks(12); }
    }

    /** Une étape qui échoue ne bloque pas les autres captures. */
    static void step(String name, Runnable r) {
        try { r.run(); } catch (Throwable t) { log("ÉTAPE RATÉE " + name + " : " + t); t.printStackTrace(); }
    }

    /** Têtes des amis = skins officiels du jeu (Alex, Kai…). */
    static void heads(ClientGameTestContext ctx) {
        ctx.runOnClient(mc -> {
            for (var e : bots.entrySet()) putHead(mc, e.getValue()[0], e.getKey().toLowerCase());
            String steve = readOr("B.id", null);
            if (steve != null) putHead(mc, steve.split(" ")[1], "steve");
        });
    }

    static void putHead(net.minecraft.client.Minecraft mc, String uuid, String skin) {
        try (var in = mc.getResourceManager().open(Identifier.withDefaultNamespace("textures/entity/player/wide/" + skin + ".png"))) {
            SkinHeads.put(uuid, javax.imageio.ImageIO.read(in));
        } catch (Exception e) { log("tête " + skin + " : " + e); }
    }

    static String readOr(String name, String def) {
        try { return Files.exists(SC.resolve(name)) ? Files.readString(SC.resolve(name)).trim() : def; } catch (Exception e) { return def; }
    }

    // ---------------------------------------------------------------- décor

    static float[] viewpoint(TestSingleplayerContext world, BlockPos c) {
        return world.getServer().computeOnServer(srv -> {
            var lvl = srv.overworld();
            int bx = c.getX(), bz = c.getZ(), best = -999, px = bx, pz = bz;
            for (int r = 24; r <= 44; r += 10)
                for (int a = 0; a < 360; a += 20) {
                    int x = bx + (int) (Math.cos(Math.toRadians(a)) * r), z = bz + (int) (Math.sin(Math.toRadians(a)) * r);
                    lvl.getChunk(x >> 4, z >> 4);
                    int h = lvl.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, x, z);
                    int g = lvl.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
                    if (h == g && h > best && !lvl.getBlockState(new BlockPos(x, h - 1, z)).liquid()) { best = h; px = x; pz = z; }
                }
            lvl.getChunk(bx >> 4, bz >> 4);
            int cy = lvl.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, bx, bz);
            double dx = bx - px, dz = bz - pz;
            float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
            float pitch = (float) Math.max(-5, Math.min(25, Math.toDegrees(Math.atan2(best + 1.6 - cy, Math.hypot(dx, dz)))));
            var src = srv.createCommandSourceStack();
            srv.getCommands().performPrefixedCommand(src, "tp @a " + px + " " + best + " " + pz);
            srv.getCommands().performPrefixedCommand(src, "fill " + (px - 6) + " " + best + " " + (pz - 6) + " " + (px + 6) + " " + (best + 2) + " " + (pz + 6) + " air replace minecraft:tall_grass");
            srv.getCommands().performPrefixedCommand(src, "fill " + (px - 6) + " " + best + " " + (pz - 6) + " " + (px + 6) + " " + (best + 2) + " " + (pz + 6) + " air replace minecraft:short_grass");
            log("point de vue " + px + " " + best + " " + pz + " yaw " + yaw);
            return new float[]{yaw, pitch};
        });
    }

    static void look(ClientGameTestContext ctx, float yaw, float pitch) {
        ctx.runOnClient(mc -> { mc.player.setYRot(yaw); mc.player.setXRot(pitch); mc.player.setYHeadRot(yaw); });
    }

    // ---------------------------------------------------------------- test

    @Override
    public void runTest(ClientGameTestContext ctx) {
        String only = System.getenv("MCPHONE_ONLY");
        if (only == null || !only.contains("showcase")) return;
        ctx.getInput().resizeWindow(W, H);
        String biome = System.getenv().getOrDefault("MCPHONE_SC_BIOME", "cherry_grove");
        try (TestSingleplayerContext world = ctx.worldBuilder().setUseConsistentSettings(false).adjustSettings(s -> {
            s.setWorldType(s.getNormalPresetList().get(0));
            s.setSeed(System.getenv().getOrDefault("MCPHONE_SC_SEED", "mcphone"));
            s.setGameMode(net.minecraft.client.gui.screens.worldselection.WorldCreationUiState.SelectedGameMode.CREATIVE);
        }).create()) {
            ctx.runOnClient(mc -> mc.options.renderDistance().set(ROLE.equals("A") ? 10 : 6));
            BlockPos found = world.getServer().computeOnServer(srv -> {
                var key = ResourceKey.create(Registries.BIOME, Identifier.withDefaultNamespace(biome));
                var p = srv.overworld().findClosestBiome3d(h -> h.is(key), BlockPos.ZERO, 6400, 32, 64);
                return p == null ? BlockPos.ZERO : p.getFirst();
            });
            float[] view = viewpoint(world, found);
            world.getServer().runCommand("weather clear");
            world.getServer().runCommand("gamerule advance_time false");
            world.getServer().runCommand("gamerule advance_weather false");
            world.getServer().runCommand("gamerule send_command_feedback false");
            world.getServer().runCommand("time set " + (ROLE.equals("A") ? "10500" : "12300"));
            ctx.runOnClient(mc -> mc.gui.hud.getChat().clearMessages(true));
            if (ROLE.equals("B")) { look(ctx, view[0] + 35, view[1]); roleB(ctx); return; }
            look(ctx, view[0] + 20, view[1] + 4);
            ctx.waitTicks(300);
            roleA(ctx, world, view);
        }
    }

    // ---------------------------------------------------------------- Steve (client B)

    void roleB(ClientGameTestContext ctx) {
        ctx.waitFor(mc -> PhoneNet.online() && Online.get().synced, 1200);
        String me = ctx.computeOnClient(mc -> Online.get().me.number() + " " + Online.get().me.uuid());
        mark("B.id", me);
        log("connecté " + me);
        ctx.getInput().pressKey(PhoneKeys.TOGGLE_PHONE);
        ctx.waitTicks(30);
        // Accepte la demande d'ami de A, puis lui écrit.
        ctx.waitFor(mc -> !Online.get().incoming.isEmpty(), 12000);
        ctx.runOnClient(mc -> Online.friendAction("friend_accept", Online.get().incoming.get(0).person().uuid()));
        ctx.waitFor(mc -> !Online.get().friends.isEmpty(), 600);
        String a = await(ctx, "me", 1200).split(" ")[0];
        ctx.waitTicks(40);
        ctx.runOnClient(mc -> Online.get().sendText(a, "Regarde la vue de ma base au coucher du soleil, on se fait un FaceTime ?"));
        mark("B.ready", "1");
        // Répond au FaceTime, garde la vue jusqu'à la fin.
        while (!Files.exists(SC.resolve("A.done"))) {
            ctx.waitFor(mc -> Calls.get().incoming() != null || Files.exists(SC.resolve("A.done")), 24000);
            if (Files.exists(SC.resolve("A.done"))) break;
            ctx.waitTicks(30);
            ctx.runOnClient(mc -> Calls.get().answer());
            log("appel décroché");
            ctx.runOnClient(mc -> PhoneOS.get().home());
            PhoneState.setOpen(false);
            ctx.waitFor(mc -> Calls.get().state() == Calls.State.NONE || Files.exists(SC.resolve("A.done")), 24000);
        }
        log("TERMINÉ");
    }

    // ---------------------------------------------------------------- Zeffut (client A)

    void roleA(ClientGameTestContext ctx, TestSingleplayerContext world, float[] view) {
        float yaw = view[0] + 20, pitch = view[1] + 4;
        ctx.waitFor(mc -> PhoneNet.online() && Online.get().synced && Online.get().privacyLoaded, 1200);
        String me = ctx.computeOnClient(mc -> Online.get().me.number() + " " + Online.get().me.uuid());
        log("connecté " + me);
        // Amis : 8 bots du relais (2 restent en demandes reçues) + Steve, vrai client.
        String bj = await(ctx, "bots.json", 2400);
        JsonObject o = JsonParser.parseString(bj).getAsJsonObject();
        for (String k : o.keySet()) bots.put(k, new String[]{o.getAsJsonObject(k).get("uuid").getAsString(), o.getAsJsonObject(k).get("number").getAsString()});
        mark("me", me);
        String[] steve = await(ctx, "B.id", 12000).split(" ");
        heads(ctx);
        await(ctx, "requested", 1200);
        ctx.waitFor(mc -> Online.get().incoming.size() >= 8, 600);
        ctx.runOnClient(mc -> {
            for (var r : new ArrayList<>(Online.get().incoming)) {
                String n = r.person().name();
                if (!n.equals("Efe") && !n.equals("Ari")) Online.friendAction("friend_accept", r.person().uuid());
            }
            Online.requestFriend(new Online.Person(steve[1], "Steve", steve[0], true));
        });
        ctx.waitFor(mc -> Online.get().friends.size() >= 7, 1200);
        await(ctx, "B.ready", 2400);
        log("amis : " + ctx.computeOnClient(mc -> Online.get().friends.size()));

        // Données locales : notes, repères GPS, journal d'appels.
        ctx.runOnClient(mc -> {
            PhoneData d = PhoneData.get();
            d.notes.clear();
            String[] notes = {"Liste de courses\n- 3 lingots de fer\n- 12 pommes dorées\n- 2 stacks de bûches de cerisier\n- Livre Raccommodage",
                    "Idées de construction\nMaison japonaise sur la colline\nPont en cerisier au-dessus de la rivière\nJardin zen avec lanternes",
                    "Coordonnées du bastion\nNether : -212 / 64 / 488\nPortail : -1690 / 72 / 3904",
                    "Ferme à fer\nIl manque 2 villageois\nPrévoir le zombie dans un bateau"};
            long t = System.currentTimeMillis();
            for (int i = 0; i < notes.length; i++) { PhoneData.Note n = new PhoneData.Note(); n.text = notes[i]; n.updated = t - i * 3_600_000L * 7; d.notes.add(n); }
            var wps = d.currentWaypoints();
            wps.clear();
            BlockPos p = mc.player.blockPosition();
            wps.add(new PhoneData.Waypoint("Maison", p.getX() + 40, p.getY(), p.getZ() - 25, "minecraft:overworld"));
            wps.add(new PhoneData.Waypoint("Village", p.getX() - 230, 70, p.getZ() + 160, "minecraft:overworld"));
            wps.add(new PhoneData.Waypoint("Mine de diamants", p.getX() + 120, -54, p.getZ() + 90, "minecraft:overworld"));
            wps.add(new PhoneData.Waypoint("Portail du Nether", p.getX() - 60, 72, p.getZ() - 140, "minecraft:overworld"));
            d.calls.clear();
            Object[][] cl = {{"Kai", false, false, false, 312, 25}, {"Noor", true, true, false, 1260, 140}, {"Alex", false, false, true, 0, 300},
                    {"Sunny", true, false, false, 95, 1500}, {"Zuri", false, true, false, 540, 3000}, {"Makena", true, false, true, 0, 5200}};
            for (Object[] c : cl) {
                PhoneData.CallLog l = new PhoneData.CallLog();
                l.number = num((String) c[0]); l.outgoing = (boolean) c[1]; l.video = (boolean) c[2]; l.missed = (boolean) c[3];
                l.seconds = (int) c[4]; l.ts = t - (int) c[5] * 60_000L;
                d.calls.add(l);
            }
            d.settings.realTime = false;
            PhoneData.save();
        });

        // Banque : quelques virements réels entre amis + bonus du jour.
        bot("Zuri", Map.of("t", "pay", "to", me.split(" ")[0], "amount", 250, "memo", "Ma part de la ferme à fer", "ref", "sc-zuri-1"));
        bot("Kai", Map.of("t", "pay", "to", me.split(" ")[0], "amount", 75, "memo", "Potions de résistance au feu", "ref", "sc-kai-1"));
        ctx.runOnClient(mc -> PhoneNet.send(Map.of("t", "daily")));
        ctx.waitTicks(20);
        ctx.runOnClient(mc -> PhoneNet.send(Map.of("t", "pay", "to", num("Alex"), "amount", 120, "memo", "Les 3 diamants, on est quittes", "ref", "sc-me-alex")));
        ctx.waitTicks(20);
        ctx.runOnClient(mc -> PhoneNet.send(Map.of("t", "pay", "to", num("Noor"), "amount", 40, "memo", "Pizza du serveur", "ref", "sc-me-noor")));

        // Conversations.
        String A = num("Alex");
        bot("Makena", Map.of("t", "sms", "to", me.split(" ")[0], "body", "Tu passes sur le serveur demain soir ?"));
        bot("Zuri", Map.of("t", "sms", "to", me.split(" ")[0], "body", "Virement envoyé, merci pour le fer !"));
        ctx.waitTicks(30);
        ctx.runOnClient(mc -> Online.get().sendText(num("Sunny"), "GG pour le dragon hier soir"));
        ctx.waitTicks(10);
        bot("Sunny", Map.of("t", "sms", "to", me.split(" ")[0], "body", "Merci ! On remet ça ce week-end"));
        ctx.waitTicks(30);

        // Groupe « Équipe Nether ».
        ctx.runOnClient(mc -> Online.get().createGroup(List.of(num("Kai"), num("Noor"), num("Sunny")), "Équipe Nether", k -> { }));
        ctx.waitFor(mc -> !Online.get().groups.isEmpty(), 400);
        String gid = ctx.computeOnClient(mc -> Online.get().groups.keySet().iterator().next());
        String[][] grp = {{"Kai", "Ce soir 21 h on attaque le bastion ?"}, {"Noor", "Je ramène les potions de résistance au feu"},
                {"Sunny", "J'ai 2 stacks de lingots d'or pour les piglins"}, {"me", "Parfait, je prends l'épée en netherite"},
                {"Kai", "Rendez-vous au portail !"}};
        for (String[] l : grp) {
            if (l[0].equals("me")) ctx.runOnClient(mc -> Online.get().sendText("g:" + gid, l[1]));
            else bot(l[0], Map.of("t", "gsms", "grp", gid, "body", l[1]));
            ctx.waitTicks(25);
        }

        // Alex : photo prise avec l'appareil, réactions, accusé de lecture, « écrit… ».
        ctx.getInput().pressKey(PhoneKeys.TOGGLE_PHONE);
        ctx.waitTicks(30);
        step("camera", () -> {
            open(ctx, "camera");
            ctx.waitTicks(30);
            shot(ctx, "main-appareil-photo");
            zoom(ctx, true);
            shot(ctx, "zoom-appareil-photo");
            ctx.getInput().pressKey(InputConstants.KEY_SPACE);
            ctx.waitTicks(40);
            look(ctx, yaw + 35, pitch - 2);
            ctx.waitTicks(30);
            ctx.getInput().pressKey(InputConstants.KEY_SPACE);
            ctx.waitTicks(40);
            look(ctx, yaw - 25, pitch + 3);
            ctx.waitTicks(30);
            ctx.getInput().pressKey(InputConstants.KEY_SPACE);
            ctx.waitTicks(40);
            look(ctx, yaw, pitch);
            ctx.waitTicks(20);
        });
        bot("Alex", Map.of("t", "sms", "to", me.split(" ")[0], "body", "T'es où ? Je suis à la base"));
        ctx.waitTicks(30);
        ctx.runOnClient(mc -> Online.get().sendText(A, "Dans la forêt de cerisiers, c'est trop beau au coucher du soleil"));
        ctx.waitTicks(20);
        ctx.runOnClient(mc -> {
            List<java.io.File> l = Photos.list(false);
            try { Online.get().sendPhoto(A, javax.imageio.ImageIO.read(l.get(l.size() - 1))); } catch (Exception e) { log("photo : " + e); }
        });
        ctx.waitFor(mc -> Online.get().thread(A).stream().anyMatch(m -> m.media() > 0 && !m.pending()), 600);
        ctx.waitTicks(20);
        bot("Alex", Map.of("t", "sms", "to", me.split(" ")[0], "body", "Wow, magnifique ! Garde-moi une place, j'arrive"));
        ctx.waitTicks(30);
        long photoId = ctx.computeOnClient(mc -> Online.get().thread(A).stream().filter(m -> m.media() > 0).reduce((x, y) -> y).map(Online.Msg::canon).orElse(0L));
        bot("Alex", Map.of("t", "react", "id", photoId, "emoji", "heart"));
        ctx.runOnClient(mc -> Online.get().sendText(A, "Je t'ai fait le virement pour les diamants"));
        ctx.waitTicks(30);
        long last = ctx.computeOnClient(mc -> Online.get().thread(A).get(Online.get().thread(A).size() - 1).id());
        bot("Alex", Map.of("t", "read", "peer", me.split(" ")[0], "upTo", last));
        bot("Alex", Map.of("t", "typing", "to", me.split(" ")[0], "on", true));
        ctx.waitTicks(20);

        PhoneState.setFocused(false);
        step("messages", () -> {
            ctx.runOnClient(mc -> { PhoneOS.get().home(); PhoneOS.get().open("messages"); ((MessagesApp) PhoneOS.get().app("messages")).openWith(A); });
            ctx.waitTicks(40);
            shot(ctx, "main-messages-conversation");
            zoom(ctx, true);
            shot(ctx, "zoom-messages-conversation");
            bot("Alex", Map.of("t", "sms", "to", me.split(" ")[0], "body", "Reçu, merci ! On est quittes"));
            ctx.waitTicks(40);
            ctx.runOnClient(mc -> { var t = Online.get().thread(A); for (int i = t.size() - 1; i >= 0; i--) if (!Online.get().mine(t.get(i))) { Online.get().react(t.get(i), "like"); break; } });
            ctx.waitTicks(30);
            shot(ctx, "zoom-messages-conversation-2");
            ctx.runOnClient(mc -> ((MessagesApp) PhoneOS.get().app("messages")).openWith("g:" + gid));
            ctx.waitTicks(30);
            long mine = ctx.computeOnClient(mc -> Online.get().thread("g:" + gid).stream().filter(m -> Online.get().mine(m)).findFirst().map(Online.Msg::canon).orElse(0L));
            bot("Noor", Map.of("t", "react", "id", mine, "emoji", "like"));
            bot("Kai", Map.of("t", "react", "id", mine, "emoji", "emph"));
            bot("Sunny", Map.of("t", "typing", "grp", gid, "on", true));
            ctx.waitTicks(40);
            shot(ctx, "zoom-messages-groupe");
            zoom(ctx, false);
            shot(ctx, "main-messages-groupe");
            ctx.runOnClient(mc -> { PhoneOS.get().home(); PhoneOS.get().open("messages"); });
            ctx.waitTicks(30);
            zoom(ctx, true);
            shot(ctx, "zoom-messages-liste");
        });

        step("accueil", () -> {
            ctx.runOnClient(mc -> PhoneOS.get().home());
            ctx.waitTicks(25);
            shot(ctx, "zoom-accueil");
            zoom(ctx, false);
            shot(ctx, "main-accueil");
            zoom(ctx, true);
            drag(ctx, 60, 20, 60, 380, 6, 0, true);
            ctx.waitTicks(15);
            shot(ctx, "zoom-centre-notifications");
            drag(ctx, 140, 500, 140, 100, 5, 0, true);
            ctx.waitTicks(10);
            drag(ctx, 230, 20, 230, 360, 6, 0, true);
            ctx.waitTicks(15);
            shot(ctx, "zoom-centre-controle");
            ctx.runOnClient(mc -> PhoneOS.get().home());
            ctx.getInput().pressKey(InputConstants.KEY_ESCAPE);
            ctx.waitTicks(10);
            zoom(ctx, true);
            drag(ctx, 140, 590, 140, 420, 5, 14, true);
            ctx.waitTicks(15);
            shot(ctx, "zoom-multitache");
            ctx.runOnClient(mc -> PhoneOS.get().home());
            ctx.getInput().pressKey(InputConstants.KEY_ESCAPE);
            ctx.waitTicks(10);
        });

        step("amis", () -> {
            open(ctx, "contacts");
            zoom(ctx, true);
            shot(ctx, "zoom-amis");
            ctx.runOnClient(mc -> ((fr.zeffut.mcphone.client.apps.ContactsApp) PhoneOS.get().app("contacts")).show(num("Alex")));
            ctx.waitTicks(20);
            shot(ctx, "zoom-amis-fiche");
            zoom(ctx, false);
            shot(ctx, "main-amis-fiche");
        });

        step("telephone", () -> {
            open(ctx, "phone");
            zoom(ctx, true);
            shot(ctx, "zoom-telephone-recents");
            ctx.runOnClient(mc -> Calls.get().call(num("Kai"), false));
            ctx.waitFor(mc -> Calls.get().state() == Calls.State.ACTIVE, 400);
            ctx.waitTicks(100);
            shot(ctx, "zoom-appel");
            zoom(ctx, false);
            shot(ctx, "main-appel");
            // L'île sur l'écran de jeu, téléphone rangé.
            ctx.getInput().pressKey(PhoneKeys.TOGGLE_PHONE);
            ctx.waitTicks(40);
            shot(ctx, "jeu-ile-appel");
            ctx.getInput().pressKey(PhoneKeys.TOGGLE_PHONE);
            ctx.waitTicks(30);
            ctx.runOnClient(mc -> Calls.get().hangup());
            ctx.waitTicks(40);
        });

        step("facetime", () -> {
            open(ctx, "facetime");
            zoom(ctx, true);
            shot(ctx, "zoom-facetime-recents");
            ctx.runOnClient(mc -> Calls.get().call(steve[0], true));
            ctx.waitFor(mc -> Calls.get().state() == Calls.State.ACTIVE, 1200);
            ctx.waitFor(mc -> Calls.get().remoteFrame() != null, 1200);
            ctx.waitTicks(120);
            shot(ctx, "zoom-facetime");
            zoom(ctx, false);
            ctx.waitTicks(20);
            shot(ctx, "main-facetime");
            ctx.runOnClient(mc -> { mc.player.setYRot(yaw + 160); mc.player.setYHeadRot(yaw + 160); mc.player.setYBodyRot(yaw + 160); mc.player.setXRot(15);
                mc.options.setCameraType(CameraType.THIRD_PERSON_FRONT); });
            ctx.waitTicks(40);
            shot(ctx, "f5-facetime-face");
            ctx.runOnClient(mc -> mc.options.setCameraType(CameraType.FIRST_PERSON));
            look(ctx, yaw, pitch);
            ctx.runOnClient(mc -> Calls.get().hangup());
            ctx.waitTicks(40);
        });

        step("galerie", () -> {
            open(ctx, "gallery");
            ctx.runOnClient(mc -> Photos.invalidate());
            ctx.waitTicks(30);
            zoom(ctx, true);
            shot(ctx, "zoom-galerie");
            cursor(ctx, 46, 160);
            ctx.waitTick();
            ctx.getInput().pressMouse(InputConstants.MOUSE_BUTTON_LEFT);
            ctx.waitTicks(30);
            shot(ctx, "zoom-galerie-photo");
            zoom(ctx, false);
            shot(ctx, "main-galerie-photo");
        });

        step("musique", () -> {
            open(ctx, "music");
            MusicApp app = ctx.computeOnClient(mc -> PhoneOS.get().app("music"));
            ctx.waitFor(mc -> !Library.get().discs().isEmpty(), 400);
            zoom(ctx, true);
            shot(ctx, "zoom-musique-bibliotheque");
            ctx.runOnClient(mc -> {
                Track t = Library.get().discs().stream().filter(x -> x.title.toLowerCase().contains("pigstep")).findFirst().orElse(Library.get().discs().get(0));
                Player.get().play(t, 47, true);
            });
            ctx.waitFor(mc -> Player.get().playing() && !Player.get().loading(), 600);
            ctx.runOnClient(mc -> set(app, "nowPlayingView", true));
            ctx.waitTicks(30);
            shot(ctx, "zoom-musique-lecteur");
            zoom(ctx, false);
            shot(ctx, "main-musique-lecteur");
            ctx.runOnClient(mc -> set(app, "nowPlayingView", false));
            zoom(ctx, true);
            ctx.runOnClient(mc -> set(app, "tab", "PC"));
            ctx.waitTicks(80);
            shot(ctx, "zoom-musique-sur-le-pc");
            ctx.runOnClient(mc -> set(app, "tab", "PARTY"));
            ctx.runOnClient(mc -> Party.get().create());
            ctx.waitFor(mc -> Party.get().isHost(), 400);
            ctx.runOnClient(mc -> { Party.get().invite(num("Alex")); Party.get().invite(num("Kai")); Party.get().invite(num("Noor")); });
            ctx.waitFor(mc -> Party.get().listeners() >= 3, 1200);
            ctx.waitTicks(40);
            shot(ctx, "zoom-musique-ensemble");
            ctx.runOnClient(mc -> set(app, "nowPlayingView", true));
            ctx.waitTicks(20);
            bot("Alex", Map.of("t", "party_react", "e", "heart"));
            bot("Kai", Map.of("t", "party_react", "e", "fire"));
            ctx.waitTicks(6);
            shot(ctx, "zoom-musique-ensemble-lecteur");
            ctx.runOnClient(mc -> set(app, "nowPlayingView", false));
            zoom(ctx, false);
            ctx.runOnClient(mc -> PhoneOS.get().home());
            ctx.getInput().pressKey(PhoneKeys.TOGGLE_PHONE);
            ctx.waitTicks(40);
            shot(ctx, "jeu-ile-musique");
            ctx.getInput().pressKey(PhoneKeys.TOGGLE_PHONE);
            ctx.waitTicks(30);
        });

        step("banque", () -> {
            open(ctx, "bank");
            ctx.waitTicks(20);
            zoom(ctx, true);
            shot(ctx, "zoom-banque");
            zoom(ctx, false);
            shot(ctx, "main-banque");
            zoom(ctx, true);
            ctx.runOnClient(mc -> ((fr.zeffut.mcphone.client.apps.BankApp) PhoneOS.get().app("bank")).payTo(num("Sunny")));
            ctx.waitTicks(20);
            ctx.getInput().typeChars("64");
            ctx.waitTicks(10);
            shot(ctx, "zoom-banque-virement");
        });

        String[][] simple = {{"gps", "GPS"}, {"notes", "Notes"}, {"calculator", "Calculette"}, {"weather", "Météo"}, {"settings", "Réglages"}};
        for (String[] s : simple) step(s[0], () -> {
            open(ctx, s[0]);
            if (s[0].equals("gps")) ctx.waitTicks(40);
            if (s[0].equals("calculator")) { ctx.runOnClient(mc -> { for (char c : "1728/64*3".toCharArray()) PhoneOS.get().charTyped(c); }); ctx.waitTicks(5); }
            zoom(ctx, true);
            shot(ctx, "zoom-" + s[0]);
            if (s[0].equals("notes")) {
                ctx.runOnClient(mc -> { try { var m = fr.zeffut.mcphone.client.apps.NotesApp.class.getDeclaredMethod("edit", PhoneData.Note.class); m.setAccessible(true); m.invoke(PhoneOS.get().app("notes"), PhoneData.get().notes.get(0)); } catch (Exception e) { throw new RuntimeException(e); } });
                ctx.waitTicks(10);
                shot(ctx, "zoom-notes-edition");
            }
            zoom(ctx, false);
            shot(ctx, "main-" + s[0]);
        });

        step("reglages", () -> {
            open(ctx, "settings");
            zoom(ctx, true);
            SettingsApp app = ctx.computeOnClient(mc -> PhoneOS.get().app("settings"));
            ctx.runOnClient(mc -> set(app, "page", "PRIVACY"));
            ctx.waitTicks(20);
            shot(ctx, "zoom-reglages-confidentialite");
            ctx.runOnClient(mc -> app.openStorage());
            ctx.waitTicks(60);
            shot(ctx, "zoom-reglages-stockage");
        });

        step("sombre", () -> {
            ctx.runOnClient(mc -> { PhoneData.get().settings.dark = true; PhoneOS.get().home(); });
            ctx.waitTicks(20);
            zoom(ctx, true);
            shot(ctx, "zoom-sombre-accueil");
            ctx.runOnClient(mc -> { PhoneOS.get().open("messages"); ((MessagesApp) PhoneOS.get().app("messages")).openWith(A); });
            ctx.waitTicks(30);
            shot(ctx, "zoom-sombre-messages");
            open(ctx, "music");
            ctx.runOnClient(mc -> set(PhoneOS.get().app("music"), "nowPlayingView", true));
            ctx.waitTicks(20);
            shot(ctx, "zoom-sombre-musique");
            open(ctx, "settings");
            shot(ctx, "zoom-sombre-reglages");
            zoom(ctx, false);
            ctx.runOnClient(mc -> set(PhoneOS.get().app("music"), "nowPlayingView", false));
            ctx.runOnClient(mc -> { PhoneOS.get().home(); });
            ctx.waitTicks(20);
            shot(ctx, "main-sombre-accueil");
            ctx.runOnClient(mc -> PhoneData.get().settings.dark = false);
        });

        step("notification", () -> {
            open(ctx, "weather");
            ctx.runOnClient(mc -> PhoneOS.get().home());
            ctx.waitTicks(15);
            bot("Noor", Map.of("t", "sms", "to", me.split(" ")[0], "body", "Le bastion est à nous ! Ramène des flèches"));
            ctx.waitTicks(12);
            shot(ctx, "main-notification");
        });

        step("selfie", () -> {
            open(ctx, "camera");
            ctx.waitTicks(20);
            ctx.runOnClient(mc -> { mc.player.setYRot(yaw + 180); mc.player.setYHeadRot(yaw + 180); });
            ctx.runOnClient(mc -> Selfie.start());
            ctx.waitTicks(50);
            ctx.runOnClient(mc -> Selfie.shoot());
            ctx.waitTicks(40);
            ctx.runOnClient(mc -> Selfie.stop());
            ctx.waitTicks(20);
            look(ctx, yaw, pitch);
            open(ctx, "gallery");
            ctx.runOnClient(mc -> Photos.invalidate());
            ctx.waitTicks(30);
            zoom(ctx, true);
            cursor(ctx, 46, 160);
            ctx.waitTick();
            ctx.getInput().pressMouse(InputConstants.MOUSE_BUTTON_LEFT);
            ctx.waitTicks(30);
            shot(ctx, "zoom-galerie-selfie");
            zoom(ctx, false);
        });

        step("f5", () -> {
            ctx.runOnClient(mc -> { PhoneOS.get().home(); PhoneOS.get().open("messages"); });
            // Face caméra : le joueur tourne le dos aux cerisiers, qu'on voit derrière lui.
            ctx.runOnClient(mc -> { mc.player.setYRot(yaw + 180); mc.player.setYHeadRot(yaw + 180); mc.player.setYBodyRot(yaw + 180); mc.player.setXRot(18);
                mc.options.setCameraType(CameraType.THIRD_PERSON_FRONT); });
            ctx.waitTicks(50);
            shot(ctx, "f5-face");
            ctx.runOnClient(mc -> { mc.player.setYRot(yaw + 120); mc.player.setYHeadRot(yaw + 120); mc.player.setYBodyRot(yaw + 120); });
            ctx.waitTicks(30);
            shot(ctx, "f5-profil");
            ctx.runOnClient(mc -> { mc.options.setCameraType(CameraType.THIRD_PERSON_BACK); mc.player.setYRot(yaw); mc.player.setYHeadRot(yaw); mc.player.setYBodyRot(yaw); mc.player.setXRot(pitch); });
            ctx.waitTicks(30);
            shot(ctx, "f5-dos");
            ctx.runOnClient(mc -> mc.options.setCameraType(CameraType.FIRST_PERSON));
            look(ctx, yaw, pitch);
        });

        step("coucher", () -> {
            world.getServer().runCommand("time set 12350");
            look(ctx, view[0] + 35, view[1]);
            ctx.runOnClient(mc -> PhoneOS.get().home());
            ctx.waitTicks(60);
            shot(ctx, "hero-coucher-de-soleil");
        });
        mark("A.done", "1");
        Party.get().leave();
        log("TERMINÉ");
    }
}
