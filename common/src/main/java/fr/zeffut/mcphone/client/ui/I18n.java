package fr.zeffut.mcphone.client.ui;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import fr.zeffut.mcphone.client.data.PhoneData;
import net.minecraft.client.Minecraft;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Traductions de l'interface du téléphone (style gettext).
 * <p>
 * Le texte source (français) sert de clé : {@code tr("Annuler")}. Les traductions sont dans
 * les fichiers de langue Minecraft {@code assets/mcphone/lang/<code>.json}, sous la clé
 * {@code "mcphone.t.<texte français>"}. La langue suit celle du jeu (ou le réglage du téléphone),
 * avec repli : langue voisine (es_mx → es_es…) → anglais → texte français.
 * <p>
 * Formats : {@code tr("Appel de %s", nom)} (placeholders Java, %1$s pour réordonner).
 * Pluriels : {@code trn(n, "1 message", "%d messages")} ; la clé est la forme plurielle, les
 * traductions peuvent donner des variantes {@code "…#one"}, {@code "…#few"}, {@code "…#many"}.
 */
public final class I18n {
    public static final String PREFIX = "mcphone.t.";

    /** Langues proposées dans Réglages (code Minecraft → nom dans sa langue). */
    public static final String[][] LANGUAGES = {
            {"en_us", "English"}, {"fr_fr", "Français"}, {"es_es", "Español"}, {"pt_br", "Português (Brasil)"},
            {"de_de", "Deutsch"}, {"it_it", "Italiano"}, {"nl_nl", "Nederlands"}, {"pl_pl", "Polski"},
            {"cs_cz", "Čeština"}, {"hu_hu", "Magyar"}, {"sv_se", "Svenska"}, {"tr_tr", "Türkçe"},
            {"ru_ru", "Русский"}, {"uk_ua", "Українська"}, {"vi_vn", "Tiếng Việt"}, {"id_id", "Bahasa Indonesia"},
            {"zh_cn", "简体中文"}, {"zh_tw", "繁體中文"}, {"ja_jp", "日本語"}, {"ko_kr", "한국어"},
    };

    private static final Map<String, Map<String, String>> CACHE = new HashMap<>();
    private static String cachedCode;
    private static Map<String, String> primary, english;

    private I18n() { }

    /** Code de langue en vigueur (ex. « fr_fr »). */
    public static String code() {
        String s = "auto";
        try { s = PhoneData.get().settings.language; } catch (Throwable ignored) { }
        if (s != null && !s.isEmpty() && !s.equals("auto")) return s;
        try { return Minecraft.getInstance().options.languageCode.toLowerCase(Locale.ROOT); }
        catch (Throwable t) { return "en_us"; }
    }

    /** Locale Java correspondant à la langue en vigueur (dates, nombres). */
    public static Locale locale() {
        String c = code();
        int i = c.indexOf('_');
        if (i < 0) return Locale.forLanguageTag(c);
        String lang = c.substring(0, i), region = c.substring(i + 1).toUpperCase(Locale.ROOT);
        if (lang.equals("zh") && (region.equals("TW") || region.equals("HK"))) return Locale.TRADITIONAL_CHINESE;
        return Locale.of(lang, region);
    }

    /** Langue en vigueur sans région (ex. « fr », « zh »). */
    public static String lang() {
        String c = code();
        int i = c.indexOf('_');
        return i < 0 ? c : c.substring(0, i);
    }

    /** Marque un texte à traduire plus tard (constantes) : le traduire à l'affichage avec tr(). */
    public static String N_(String fr) { return fr; }

    public static String tr(String fr) {
        if (fr == null || fr.isEmpty()) return fr;
        String v = lookup(fr);
        return v == null ? fr : v;
    }

    public static String tr(String fr, Object... args) {
        String f = tr(fr);
        try { return String.format(locale(), f, args); }
        catch (Exception e) { return String.format(Locale.ROOT, fr, args); }
    }

    /** Pluriel : {@code one} pour n == 1 (forme française), sinon {@code other} ; %d = n. */
    public static String trn(long n, String one, String other, Object... more) {
        Object[] args = new Object[more.length + 1];
        args[0] = n;
        System.arraycopy(more, 0, args, 1, more.length);
        String v = null;
        if (!isFrench()) {
            String cat = pluralCategory(n);
            v = lookup(other + "#" + cat);
            if (v == null) v = lookup(cat.equals("one") ? one : other);
        }
        if (v == null) v = Math.abs(n) <= 1 ? one : other;
        try { return String.format(locale(), v, args); }
        catch (Exception e) { return String.format(Locale.ROOT, other, args); }
    }

    private static boolean isFrench() { return lang().equals("fr"); }

    private static String patternsCode;
    private static java.util.List<Object[]> patterns = java.util.List.of();

    /**
     * Texte venu du relais (raison d'erreur, fin d'appel…) : traduction exacte, sinon reconnaissance
     * d'un modèle « %s n'est pas connecté » pour garder le pseudo.
     */
    public static synchronized String trMsg(String fr) {
        if (fr == null || fr.isEmpty()) return fr;
        String v = lookup(fr);
        if (v != null) return v;
        if (isFrench()) return fr;
        String c = code();
        if (!c.equals(patternsCode)) {
            patternsCode = c;
            java.util.List<Object[]> list = new java.util.ArrayList<>();
            java.util.Set<String> keys = new java.util.HashSet<>(english().keySet());
            keys.addAll(primary.keySet());
            for (String k : keys) {
                String src = k.substring(PREFIX.length());
                if (!src.contains("%s") || src.contains("#")) continue;
                StringBuilder re = new StringBuilder("^");
                String[] parts = src.split("%s", -1);
                for (int i = 0; i < parts.length; i++) {
                    if (i > 0) re.append("(.+?)");
                    re.append(java.util.regex.Pattern.quote(parts[i]));
                }
                re.append("$");
                list.add(new Object[]{java.util.regex.Pattern.compile(re.toString(), java.util.regex.Pattern.DOTALL), src});
            }
            patterns = list;
        }
        for (Object[] p : patterns) {
            java.util.regex.Matcher m = ((java.util.regex.Pattern) p[0]).matcher(fr);
            if (!m.matches()) continue;
            Object[] args = new Object[m.groupCount()];
            for (int i = 0; i < args.length; i++) args[i] = m.group(i + 1);
            return tr((String) p[1], args);
        }
        return fr;
    }

    /** Catégorie de pluriel CLDR simplifiée : one / few / many / other. */
    static String pluralCategory(long n) {
        long a = Math.abs(n), m10 = a % 10, m100 = a % 100;
        switch (lang()) {
            case "fr", "pt": return a <= 1 ? "one" : "other";
            case "ru", "uk":
                if (m10 == 1 && m100 != 11) return "one";
                if (m10 >= 2 && m10 <= 4 && (m100 < 12 || m100 > 14)) return "few";
                return "many";
            case "pl":
                if (a == 1) return "one";
                if (m10 >= 2 && m10 <= 4 && (m100 < 12 || m100 > 14)) return "few";
                return "many";
            case "cs":
                if (a == 1) return "one";
                if (a >= 2 && a <= 4) return "few";
                return "other";
            case "zh", "ja", "ko", "vi", "id", "th": return "other";
            default: return a == 1 ? "one" : "other";
        }
    }

    private static synchronized String lookup(String fr) {
        String c = code();
        if (!c.equals(cachedCode)) {
            cachedCode = c;
            primary = load(c);
            if (primary.isEmpty()) primary = load(neighbour(c));
        }
        if (c.startsWith("fr_")) {
            String v = primary.get(PREFIX + fr);
            return v; // français : texte source sauf correction explicite
        }
        String v = primary.get(PREFIX + fr);
        if (v == null) v = english().get(PREFIX + fr);
        return v;
    }

    private static Map<String, String> english() {
        if (english == null) english = load("en_us");
        return english;
    }

    /** Langue voisine quand la variante régionale n'a pas de fichier. */
    static String neighbour(String c) {
        if (c.startsWith("es_")) return "es_es";
        if (c.startsWith("pt_")) return "pt_br";
        if (c.equals("zh_hk")) return "zh_tw";
        if (c.startsWith("zh_")) return "zh_cn";
        if (c.startsWith("de_")) return "de_de";
        if (c.startsWith("fr_")) return "fr_fr";
        if (c.startsWith("nl_")) return "nl_nl";
        if (c.startsWith("it_")) return "it_it";
        if (c.startsWith("sv_")) return "sv_se";
        if (c.equals("rpr") || c.startsWith("ru_")) return "ru_ru";
        return "en_us";
    }

    static Map<String, String> load(String code) {
        return CACHE.computeIfAbsent(code, k -> {
            Map<String, String> m = new HashMap<>();
            try (InputStream in = I18n.class.getResourceAsStream("/assets/mcphone/lang/" + k + ".json")) {
                if (in == null) return m;
                JsonObject o = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
                for (Map.Entry<String, JsonElement> e : o.entrySet())
                    if (e.getKey().startsWith(PREFIX)) m.put(e.getKey(), e.getValue().getAsString());
            } catch (Exception ignored) { }
            return m;
        });
    }

    /** Nom de la langue en vigueur, pour les Réglages. */
    public static String languageName(String code) {
        for (String[] l : LANGUAGES) if (l[0].equals(code)) return l[1];
        return code;
    }
}
