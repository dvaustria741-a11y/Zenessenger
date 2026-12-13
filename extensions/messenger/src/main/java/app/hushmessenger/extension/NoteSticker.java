package app.hushmessenger.extension;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

/**
 * Emoji stickers on a note: one big and one small, each with a place, tilt and size. Part of the Note bubble switch, and a
 * test: whether Facebook keeps a sticker an app adds to a note is not verified.
 *
 * Read from 588.1.0.66.98's dex: the note screens draw an EMOJI NotePresentationDecoration as text (LX/4vD) and keep only
 * the DECORATION_SMALL and DECORATION_STANDARD ones; backgrounds are dropped. The Msys send path serializes the emoji and
 * its size. The GraphQL send path leaves both out, so onAsset adds them there, under the names the Msys path uses. Whether
 * the GraphQL server accepts those two names is not known.
 */
public final class NoteSticker {
    private static final String BIG = "note_sticker_big";
    private static final String SMALL = "note_sticker_small";
    private static final String DECORATION_CLASS = "com.facebook.presence.note.presentation.models.NotePresentationDecoration";

    /** The decorations built for the last note, so onAsset never touches one Messenger made itself. */
    private static volatile List<Object> ours = new ArrayList<>();

    private NoteSticker() {
    }

    /** One saved sticker: what it shows, where (in dp), its tilt in degrees and its text size. */
    static final class Pick {
        final String emoji;
        final int x, y, tilt, size;

        Pick(String emoji, int x, int y, int tilt, int size) {
            this.emoji = emoji;
            this.x = x;
            this.y = y;
            this.tilt = tilt;
            this.size = size;
        }

        String save() {
            return emoji + "\n" + x + "\n" + y + "\n" + tilt + "\n" + size;
        }
    }

    /** The sticker in a saved value, or null when it holds none. */
    static Pick parse(String saved) {
        if (saved == null) return null;
        String[] parts = saved.split("\n");
        if (parts.length != 5 || parts[0].trim().isEmpty()) return null;
        try {
            return new Pick(parts[0].trim(), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]),
                Integer.parseInt(parts[3]), Integer.parseInt(parts[4]));
        } catch (NumberFormatException error) {
            return null;
        }
    }

    private static Pick saved(String key) {
        SharedPreferences prefs = Settings.preferences;
        return prefs == null ? null : parse(prefs.getString(key, null));
    }

    static boolean any() {
        return saved(BIG) != null || saved(SMALL) != null;
    }

    /** The small and the big decoration to send, each null when not set. */
    static Object[] decorations(ClassLoader loader) throws ReflectiveOperationException {
        Object small = build(loader, saved(SMALL), "DECORATION_SMALL");
        Object big = build(loader, saved(BIG), "DECORATION_STANDARD");
        List<Object> made = new ArrayList<>();
        if (small != null) made.add(small);
        if (big != null) made.add(big);
        ours = made;
        return new Object[] {small, big};
    }

    private static Object build(ClassLoader loader, Pick pick, String use) throws ReflectiveOperationException {
        if (pick == null) return null;
        Class<?> type = Class.forName(DECORATION_CLASS, false, loader);
        for (Constructor<?> candidate : type.getConstructors()) {
            Class<?>[] p = candidate.getParameterTypes();
            // (type, use, width, height, play count, font size, asset id, source, emoji, anchor x, anchor y, x, y, rotation)
            if (p.length != 14 || !p[0].isEnum() || !p[1].isEnum() || p[5] != Integer.class || p[8] != String.class
                || p[13] != float.class) continue;
            return candidate.newInstance(constant(p[0], "EMOJI"), constant(p[1], use), null, null, null, pick.size,
                null, null, pick.emoji, 0f, 0f, (float) pick.x, (float) pick.y, (float) pick.tilt);
        }
        throw new NoSuchMethodException(DECORATION_CLASS + " constructor");
    }

    private static Object constant(Class<?> type, String name) throws NoSuchFieldException {
        for (Object value : type.getEnumConstants()) if (((Enum<?>) value).name().equals(name)) return value;
        throw new NoSuchFieldException(type.getName() + "." + name);
    }

    /** Called from the GraphQL send path for each decoration: adds the emoji and size that path leaves out. */
    public static void onAsset(Object input, Object decoration) {
        try {
            if (input == null || !Settings.noteBubble()) return;
            boolean mine = false;
            for (Object made : ours) mine |= made == decoration;
            if (!mine) return;
            Field emoji = decoration.getClass().getDeclaredField("A0A");
            Field size = decoration.getClass().getDeclaredField("A08");
            emoji.setAccessible(true);
            size.setAccessible(true);
            input.getClass().getMethod("A0F", String.class, String.class).invoke(input, "emoji", emoji.get(decoration));
            input.getClass().getMethod("A0E", String.class, Integer.class).invoke(input, "font_size", size.get(decoration));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            Settings.hookFailed(NoteBubble.KEY, "Can't add the note sticker", error);
        }
    }

    // ---------------------------------------------------------------------------------------------------- editor

    private static final class Editor {
        final EditText emoji;
        final SeekBar x, y, tilt, size;

        Editor(Activity activity, LinearLayout into, String title, Pick pick, Pick start) {
            Pick shown = pick == null ? start : pick;
            label(activity, into, title);
            emoji = new EditText(activity);
            emoji.setHint("Emoji (empty = no sticker)");
            emoji.setSingleLine(true);
            emoji.setText(pick == null ? "" : pick.emoji);
            into.addView(emoji);
            x = bar(activity, into, "Left / right", -100, 200, shown.x);
            y = bar(activity, into, "Up / down", -100, 100, shown.y);
            tilt = bar(activity, into, "Tilt", -180, 180, shown.tilt);
            size = bar(activity, into, "Size", 8, 60, shown.size);
        }

        /** The value to save, or null for no sticker. */
        String value() {
            String text = emoji.getText().toString().replace("\n", " ").trim();
            if (text.isEmpty()) return null;
            return new Pick(text, x.getProgress() - 100, y.getProgress() - 100, tilt.getProgress() - 180,
                size.getProgress() + 8).save();
        }

        private static void label(Activity activity, LinearLayout into, String text) {
            TextView view = new TextView(activity);
            view.setText(text);
            into.addView(view);
        }

        private static SeekBar bar(Activity activity, LinearLayout into, String title, int min, int max, int value) {
            label(activity, into, title);
            SeekBar bar = new SeekBar(activity);
            bar.setMax(max - min);
            bar.setProgress(Math.max(min, Math.min(max, value)) - min);
            into.addView(bar);
            return bar;
        }
    }

    static void open(Activity activity) {
        try {
            LinearLayout column = new LinearLayout(activity);
            column.setOrientation(LinearLayout.VERTICAL);
            int pad = Math.round(20 * activity.getResources().getDisplayMetrics().density);
            column.setPadding(pad, pad / 2, pad, 0);
            Editor big = new Editor(activity, column, "Big sticker", saved(BIG), new Pick("", 0, 0, 0, 32));
            Editor small = new Editor(activity, column, "Small sticker", saved(SMALL), new Pick("", 60, 0, 0, 16));
            ScrollView scroll = new ScrollView(activity);
            scroll.addView(column);
            new AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Note stickers (test)")
                .setView(scroll)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save", (dialog, which) -> {
                    SharedPreferences prefs = Settings.preferences;
                    if (prefs != null) prefs.edit().putString(BIG, big.value()).putString(SMALL, small.value()).apply();
                })
                .show();
        } catch (RuntimeException | LinkageError error) {
            Settings.hookFailed(NoteBubble.KEY, "Can't open the note sticker editor", error);
        }
    }
}
