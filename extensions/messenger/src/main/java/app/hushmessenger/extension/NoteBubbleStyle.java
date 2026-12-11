package app.hushmessenger.extension;

import java.util.Locale;

/**
 * The picked note bubble as plain numbers: gradient colors, direction, text color and whether it moves. No Android
 * classes here, so every rule can be checked off the phone. Colors are 0xAARRGGBB ints the way Messenger's own
 * NoteBubbleStyle holds them.
 *
 * The animation rides in the text color's alpha: 0xFE means "animate", 0xFF is a plain bubble. One step of alpha is
 * invisible to the eye, an unpatched viewer draws the text normally, and it never touches the U+2063 music length marker
 * that lives in the note's text.
 */
final class NoteBubbleStyle {
    static final int MIN_COLORS = 2;
    static final int MAX_COLORS = 4;
    /** Messenger's own direction codes: 0 top to bottom, 1 top-left to bottom-right, 2 bottom-left to top-right, 3 left to right. */
    static final int DIRECTIONS = 4;
    static final int DEFAULT_DIRECTION = 1;
    static final int ALPHA_ANIMATED = 0xFE;
    static final int ALPHA_PLAIN = 0xFF;
    /** One full loop of the moving gradient, in milliseconds. */
    static final long PERIOD_MS = 6000;
    static final int[] DEFAULT_COLORS = {0xFF6A11CB, 0xFF2575FC};

    private NoteBubbleStyle() {
    }

    /** One color from "RRGGBB" (a leading # is allowed), always opaque, or null when it isn't six hex digits. */
    static Integer parseColor(String text) {
        if (text == null) return null;
        String hex = text.trim();
        if (hex.startsWith("#")) hex = hex.substring(1);
        if (hex.length() != 6) return null;
        for (int i = 0; i < 6; i++) if (Character.digit(hex.charAt(i), 16) < 0) return null;
        return 0xFF000000 | Integer.parseInt(hex, 16);
    }

    static String formatColor(int color) {
        return String.format(Locale.ROOT, "%06X", color & 0xFFFFFF);
    }

    /** The colors in a saved "RRGGBB,RRGGBB" list, or null unless there are MIN_COLORS to MAX_COLORS valid ones. */
    static int[] parseColors(String csv) {
        if (csv == null || csv.isEmpty()) return null;
        String[] parts = csv.split(",");
        if (parts.length < MIN_COLORS || parts.length > MAX_COLORS) return null;
        int[] colors = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            Integer color = parseColor(parts[i]);
            if (color == null) return null;
            colors[i] = color;
        }
        return colors;
    }

    static String formatColors(int[] colors) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < colors.length; i++) {
            if (i > 0) out.append(',');
            out.append(formatColor(colors[i]));
        }
        return out.toString();
    }

    static int direction(String saved) {
        try {
            int value = Integer.parseInt(saved == null ? "" : saved.trim());
            return value >= 0 && value < DIRECTIONS ? value : DEFAULT_DIRECTION;
        } catch (NumberFormatException error) {
            return DEFAULT_DIRECTION;
        }
    }

    /** Black or white, whichever reads better on the average of the colors. */
    static int autoText(int[] colors) {
        double red = 0, green = 0, blue = 0;
        for (int color : colors) {
            red += (color >> 16) & 0xFF;
            green += (color >> 8) & 0xFF;
            blue += color & 0xFF;
        }
        int n = Math.max(1, colors.length);
        double luminance = (0.2126 * red + 0.7152 * green + 0.0722 * blue) / n;
        return luminance > 150 ? 0xFF000000 : 0xFFFFFFFF;
    }

    /** The text color a note is sent with: the picked RGB, or the automatic one, with alpha saying whether it animates. */
    static int textColor(String savedText, int[] colors, boolean animate) {
        Integer picked = parseColor(savedText);
        int base = picked != null ? picked : autoText(colors);
        return ((animate ? ALPHA_ANIMATED : ALPHA_PLAIN) << 24) | (base & 0xFFFFFF);
    }

    static boolean isAnimated(int textColor) {
        return (textColor >>> 24) == ALPHA_ANIMATED;
    }

    /** The gradient's start and end as fractions of the bounds, in x0, y0, x1, y1 order, for a direction code. */
    static float[] line(int direction) {
        switch (direction) {
            case 0: return new float[] {0f, 0f, 0f, 1f};
            case 2: return new float[] {0f, 1f, 1f, 0f};
            case 3: return new float[] {0f, 0f, 1f, 0f};
            default: return new float[] {0f, 0f, 1f, 1f};
        }
    }

    /** How far, in pixels, a mirrored gradient of this length has moved at a moment: one loop is twice its length. */
    static float offset(long nowMs, long periodMs, float length) {
        if (periodMs <= 0) return 0f;
        long into = ((nowMs % periodMs) + periodMs) % periodMs;
        return length * 2f * (into / (float) periodMs);
    }
}
