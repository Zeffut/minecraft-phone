package fr.zeffut.mcphone;

import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class PhoneMod {
    public static final String MOD_ID = "mcphone";
    public static final Logger LOG = LoggerFactory.getLogger("Minecraft Phone");

    private PhoneMod() {}

    private static String version = "dev";

    public static void setVersion(String v) { version = v; }

    public static String version() { return version; }

    public static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath(MOD_ID, path);
    }
}
