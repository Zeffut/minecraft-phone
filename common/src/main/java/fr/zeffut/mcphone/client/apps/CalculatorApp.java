package fr.zeffut.mcphone.client.apps;
import static fr.zeffut.mcphone.client.ui.I18n.tr;
import static fr.zeffut.mcphone.client.ui.I18n.N_;

import fr.zeffut.mcphone.client.ui.App;
import fr.zeffut.mcphone.client.ui.Ctx;
import fr.zeffut.mcphone.client.ui.Ui;
import com.mojang.blaze3d.platform.InputConstants;

import java.awt.*;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;

/** Calculatrice (souris ou clavier numérique). */
public final class CalculatorApp extends App {
    private BigDecimal acc;
    private String op;
    private String entry = "0";
    private boolean fresh = true;

    public CalculatorApp() { super("calculator", N_("Calculette")); }

    @Override public Color background() { return Color.BLACK; }
    @Override public boolean lightStatusBar() { return true; }

    private static final String[][] KEYS = {
            {"AC", "±", "%", "÷"}, {"7", "8", "9", "×"}, {"4", "5", "6", "−"}, {"1", "2", "3", "+"}, {"0", "", ",", "="}};

    @Override
    public void render(Graphics2D g, Ctx ctx) {
        Ui.fill(g, Color.BLACK, 0, 0, Ui.W, Ui.H, 0);
        String shown = entry.replace('.', ',');
        Font f = Ui.font(400, 58);
        while (Ui.width(g, shown, f) > 248 && f.getSize2D() > 20) f = f.deriveFont(f.getSize2D() - 4);
        Ui.text(g, shown, Ui.W - 18, 238, f, Color.WHITE, Ui.Align.RIGHT);
        double size = 56, gap = 10, x0 = 14, y0 = 262;
        for (int r = 0; r < KEYS.length; r++) {
            for (int c = 0; c < 4; c++) {
                String k = KEYS[r][c];
                if (k.isEmpty()) continue;
                double x = x0 + c * (size + gap), y = y0 + r * (size + gap);
                double w = k.equals("0") ? size * 2 + gap : size;
                Color bg = c == 3 ? (k.equals(op) && fresh ? Color.WHITE : Ui.ORANGE) : r == 0 ? new Color(0xA5A5A5) : new Color(0x333333);
                Color fg = c == 3 && k.equals(op) && fresh ? Ui.ORANGE : r == 0 && c < 3 ? Color.BLACK : Color.WHITE;
                if (ctx.hover(x, y, w, size)) bg = Ui.mix(bg, Color.WHITE, 0.15);
                Ui.fill(g, bg, x, y, w, size, size / 2);
                double tx = k.equals("0") ? x + size / 2 : x + w / 2;
                Ui.text(g, k, tx, y + size / 2 + 9, Ui.font(r == 0 ? 600 : 400, r == 0 ? 20 : 26), fg, Ui.Align.CENTER);
                final String key = k;
                ctx.button(x, y, w, size, () -> press(key));
            }
        }
    }

    private void press(String k) {
        switch (k) {
            case "AC" -> { acc = null; op = null; entry = "0"; fresh = true; }
            case "±" -> { if (!entry.equals("0")) entry = entry.startsWith("-") ? entry.substring(1) : "-" + entry; }
            case "%" -> entry = fmt(new BigDecimal(entry).divide(BigDecimal.valueOf(100), MathContext.DECIMAL64));
            case "÷", "×", "−", "+" -> { if (!fresh || acc == null) compute(); op = k; fresh = true; }
            case "=" -> { compute(); op = null; fresh = true; }
            case "," -> { if (fresh) { entry = "0."; fresh = false; } else if (!entry.contains(".")) entry += "."; }
            default -> {
                if (fresh || entry.equals("0")) { entry = k; fresh = false; }
                else if (entry.replace("-", "").replace(".", "").length() < 12) entry += k;
            }
        }
    }

    private void compute() {
        BigDecimal cur = new BigDecimal(entry);
        if (acc == null || op == null) { acc = cur; entry = fmt(acc); return; }
        try {
            acc = switch (op) {
                case "÷" -> acc.divide(cur, MathContext.DECIMAL64);
                case "×" -> acc.multiply(cur, MathContext.DECIMAL64);
                case "−" -> acc.subtract(cur);
                default -> acc.add(cur);
            };
            entry = fmt(acc);
        } catch (ArithmeticException e) {
            entry = tr("Erreur"); acc = null; op = null; entry = "0";
        }
    }

    private static String fmt(BigDecimal v) {
        BigDecimal r = v.round(new MathContext(10, RoundingMode.HALF_UP)).stripTrailingZeros();
        String s = r.abs().compareTo(new BigDecimal("1e12")) >= 0 ? r.toString() : r.toPlainString();
        return s.equals("-0") ? "0" : s;
    }

    @Override
    public boolean charTyped(char c) {
        String m = switch (c) {
            case '/' -> "÷"; case '*', 'x' -> "×"; case '-' -> "−"; case '+' -> "+"; case '=' -> "=";
            case '.', ',' -> ","; case '%' -> "%";
            default -> Character.isDigit(c) ? String.valueOf(c) : null;
        };
        if (m == null) return false;
        press(m);
        return true;
    }

    @Override
    public boolean keyPressed(int key, int mods) {
        if (key == InputConstants.KEY_RETURN || key == InputConstants.KEY_NUMPADENTER) { press("="); return true; }
        if (key == InputConstants.KEY_DELETE) { press("AC"); return true; }
        return false;
    }
}
