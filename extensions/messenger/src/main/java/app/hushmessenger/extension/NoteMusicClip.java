package app.hushmessenger.extension;

import android.os.Bundle;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Notes music clip length. A note's song plays as a window that starts where the clip was trimmed to and lasts 30
 * seconds. Messenger writes that 30 seconds in two places this class takes over, with the length picked in settings:
 *
 *  - the clip editor opens with its length field at 30000 ms, which sizes its trim window and the number in its circle,
 *    so [editorOpened] sets that field when the editor opens for a Notes song, and moves the start in if the song would
 *    end before the clip does, and
 *  - the player factory ends the window at start + a number every Notes view hands it, and the number is always 30000,
 *    so [playMs] swaps that for the picked length, and
 *  - a viewer pauses the song with its own timer and draws its progress ring from the same literal: the viewer screens'
 *    clip length, the note screen's stop timer and its ring each get [playMsLong] or [playMs] too. Without them a longer
 *    window is cut off at 30 seconds.
 *
 * Messenger sends where the clip starts and nothing about how long it is, and the viewer's own copy of its code passes
 * 30000. So other people's stock Messenger very likely still plays 30 seconds of a note made with a longer clip: this
 * lengthens what plays on the phone that has the patch. Nothing here has been seen on a phone.
 *
 * The patch hands [editorOpened] the editor and the names of the editor's fields in this build, as
 * "duration|music|length|start": the editor's length field (a long), its MusicData field, MusicData's track length
 * field (a long, believed to be milliseconds) and the editor's start field (a Long, in milliseconds).
 */
public final class NoteMusicClip {
    static final String KEY = "note_music_clip";
    /** The length picked, one of [CHOICES]. Nothing saved means [STANDARD]. */
    static final String LEVEL = "note_music_clip_seconds";
    static final String FULL = "full";
    static final String[] CHOICES = {"30", "60", "90", FULL};
    /** Messenger's own length, the one the switch leaves alone. */
    static final String STANDARD = "30";
    /** What Messenger passes and starts the editor with. Only this length is ever replaced. */
    static final int STOCK_MS = 30_000;
    /**
     * How long Full song plays when the track's length isn't known. Ten minutes is an assumption: the player ends at the
     * end of the song, and no song in a note is expected to run past it.
     */
    static final int FULL_PLAY_MS = 600_000;
    /** The picker's {@code arg_product} for Notes: NotesCreationFragment puts 1 there, and Messenger's own constant for Notes is 1. */
    static final int NOTES_PRODUCT = 1;
    private static final String PRODUCT_ARGUMENT = "arg_product";
    /** Tracks shorter or longer than this are taken for a wrong field and not used to cut a clip down. Assumption. */
    static final long MIN_TRACK_MS = 10_000;
    static final long MAX_TRACK_MS = 1_800_000;

    private NoteMusicClip() {
    }

    // ---- rules, pure so they can be checked without Messenger

    /** The saved choice, or [STANDARD] for nothing or something unknown. */
    static String normalize(String saved) {
        for (String choice : CHOICES) if (choice.equals(saved)) return choice;
        return STANDARD;
    }

    /** How long a choice plays, in ms, with Full song taken as [FULL_PLAY_MS]. */
    static int windowMs(String choice) {
        String picked = normalize(choice);
        return FULL.equals(picked) ? FULL_PLAY_MS : Integer.parseInt(picked) * 1000;
    }

    static boolean trackKnown(long trackMs) {
        return trackMs >= MIN_TRACK_MS && trackMs <= MAX_TRACK_MS;
    }

    /**
     * The clip the editor opens with. Only the stock length is replaced, so a clip Messenger opened with some other
     * length stays as it is. A known track shorter than the pick limits it to the whole track, which is also what Full
     * song means when the length is known.
     */
    static long clipMs(long current, long trackMs, String choice) {
        if (current != STOCK_MS) return current;
        boolean full = FULL.equals(normalize(choice));
        if (trackKnown(trackMs)) return full ? trackMs : Math.min(windowMs(choice), trackMs);
        return windowMs(choice);
    }

    /** The start, in ms, moved in when the song would end before the clip does. A start that fits, or an unknown track, is left. */
    static long clampStartMs(long startMs, long clipMs, long trackMs) {
        if (!trackKnown(trackMs) || startMs < 0 || startMs + clipMs <= trackMs) return startMs;
        return Math.max(0, trackMs - clipMs);
    }

    /** The four field names the patch passed, or null when it didn't pass four. */
    static String[] parseLayout(String layout) {
        if (layout == null) return null;
        String[] parts = layout.split("\\|", -1);
        if (parts.length != 4) return null;
        for (String part : parts) if (part.isEmpty()) return null;
        return parts;
    }

    /** The saved choice. */
    static String picked() {
        return normalize(Settings.preferences == null ? null : Settings.preferences.getString(LEVEL, null));
    }

    // ---- hooks, public since the calls come from Messenger's code

    /** The length of a play window Messenger is about to build, from the 30000 it asked for. */
    public static int playMs(int stock) {
        try {
            if (stock != STOCK_MS || !Settings.enabled(KEY)) return stock;
            return windowMs(picked());
        } catch (LinkageError | RuntimeException error) {
            Settings.hookFailed(KEY, "Can't change the note clip length", error);
            return stock;
        }
    }

    /** The same, for the viewer screens' and the note screen's stop timer's long. */
    public static long playMsLong(long stock) {
        return stock == STOCK_MS ? playMs(STOCK_MS) : stock;
    }

    /** The clip editor, at the end of its onCreate and before it draws anything. */
    public static void editorOpened(Object editor, String layout) {
        try {
            if (editor == null || !Settings.enabled(KEY)) return;
            String[] names = parseLayout(layout);
            if (names == null) throw new IllegalStateException("Unexpected editor layout " + layout);
            if (productOf(editor) != NOTES_PRODUCT) return;
            Field duration = field(editor.getClass(), names[0], long.class);
            long current = duration.getLong(editor);
            long track = trackMs(editor, names);
            long clip = clipMs(current, track, picked());
            if (clip == current) return;
            Field start = field(editor.getClass(), names[3], Long.class);
            Object startValue = start.get(editor);
            duration.setLong(editor, clip);
            if (startValue instanceof Long) {
                long moved = clampStartMs((Long) startValue, clip, track);
                if (moved != (Long) startValue) start.set(editor, moved);
            }
        } catch (LinkageError | ReflectiveOperationException | RuntimeException error) {
            Settings.hookFailed(KEY, "Can't set the note clip length", error);
        }
    }

    /** The picker's product, from the editor's arguments, or -1 when it can't be read. */
    private static int productOf(Object editor) throws ReflectiveOperationException {
        Method arguments = editor.getClass().getMethod("getArguments");
        Object bundle = arguments.invoke(editor);
        return bundle instanceof Bundle ? ((Bundle) bundle).getInt(PRODUCT_ARGUMENT, -1) : -1;
    }

    /** The song's length in ms, or 0 when the editor has no song or the number isn't plausible. */
    private static long trackMs(Object editor, String[] names) throws ReflectiveOperationException {
        Object music = field(editor.getClass(), names[1], null).get(editor);
        if (music == null) return 0;
        long length = field(music.getClass(), names[2], long.class).getLong(music);
        return trackKnown(length) ? length : 0;
    }

    /** The field called [name] of [type] (or of any type when null) in [owner] or above it, made reachable. */
    private static Field field(Class<?> owner, String name, Class<?> type) throws NoSuchFieldException {
        for (Class<?> at = owner; at != null && at != Object.class; at = at.getSuperclass()) {
            try {
                Field found = at.getDeclaredField(name);
                if (type != null && found.getType() != type) continue;
                found.setAccessible(true);
                return found;
            } catch (NoSuchFieldException next) {
                // keep looking up the class chain
            }
        }
        throw new NoSuchFieldException(owner.getName() + "." + name);
    }
}
