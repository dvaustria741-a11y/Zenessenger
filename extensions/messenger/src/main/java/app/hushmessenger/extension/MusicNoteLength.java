package app.hushmessenger.extension;

import java.lang.reflect.Field;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Music note length. Messenger plays every music note for 30 seconds and nothing the poster picks travels with the note,
 * so the chosen length rides in the note's own text as a short invisible marker at its end: an invisible separator
 * followed by one zero-width code character. A viewer who also runs this patch reads the marker back, drops it from the
 * text and plays that length. Everyone else hears the stock 30 seconds, and what they see of the marker is nothing.
 *
 * The viewer stops a note's song with a timer whose delay is the clip length its screen component is built with, so
 * that component's length is what this class replaces; the player's own length argument is only used for clips with a
 * start offset.
 *
 * One song address keeps one length, the last note seen with it, so two notes with the same song and different lengths
 * can swap. Whether the server keeps these characters, and whether the song file behind a note is longer than 30 seconds, are not
 * verified: both need a note posted from one account and played on another.
 */
public final class MusicNoteLength {
    static final String KEY = "music_note_length";
    /** The length picked, one of [LEVELS]. Nothing saved means [STANDARD]. */
    static final String LEVEL = "music_note_length_level";
    static final String[] LEVELS = {"30", "60", "90", "full"};
    static final String STANDARD = "60";

    /** Messenger's own length in milliseconds, which a note without a marker keeps. */
    public static final int STOCK_MS = 30_000;
    /** What "full song" asks the player for: an hour, longer than any song, so the track's own end stops it. */
    static final int FULL_MS = 3_600_000;

    private static final char MARK = '\u2063';
    private static final char CODE_60 = '\u200B';
    private static final char CODE_90 = '\u200C';
    private static final char CODE_FULL = '\u200D';

    private MusicNoteLength() {
    }

    /** The picked level, or [STANDARD] when nothing valid is saved. */
    static String picked() {
        String saved = Settings.preferences == null ? null : Settings.preferences.getString(LEVEL, null);
        for (String level : LEVELS) if (level.equals(saved)) return level;
        return STANDARD;
    }

    /** A level's length in milliseconds, or 0 for a level this build doesn't know. */
    static int millis(String level) {
        switch (level) {
            case "30": return STOCK_MS;
            case "60": return 60_000;
            case "90": return 90_000;
            case "full": return FULL_MS;
            default: return 0;
        }
    }

    private static char code(String level) {
        switch (level) {
            case "60": return CODE_60;
            case "90": return CODE_90;
            case "full": return CODE_FULL;
            default: return 0;
        }
    }

    private static String level(char code) {
        switch (code) {
            case CODE_60: return "60";
            case CODE_90: return "90";
            case CODE_FULL: return "full";
            default: return null;
        }
    }

    /** The note text with its marker for a level. The stock 30 seconds and an unknown level add nothing. */
    static String tag(String text, String level) {
        String base = strip(text);
        char code = code(level);
        return code == 0 ? base : base + MARK + code;
    }

    /** The length a text's marker asks for, or [fallback] when it has none. */
    static int lengthOf(String text, int fallback) {
        if (text == null || text.length() < 2) return fallback;
        int end = text.length();
        if (text.charAt(end - 2) != MARK) return fallback;
        String level = level(text.charAt(end - 1));
        return level == null ? fallback : millis(level);
    }

    /** The text without a marker at its end. */
    static String strip(String text) {
        if (text == null) return "";
        int end = text.length();
        if (end >= 2 && text.charAt(end - 2) == MARK && level(text.charAt(end - 1)) != null) return text.substring(0, end - 2);
        return text;
    }

    /** Messenger 588.1.0.66.98's Note fields for the text and for the song address, read by name. */
    private static final String NOTE_TEXT_FIELD = "A0M";
    private static final String NOTE_SONG_FIELD = "A0H";
    /** The viewer's clip component (LX/Lnh): its field with the song address, the same string as the Note's A0H. */
    private static final String CARD_SONG_FIELD = "A06";
    private static final int REMEMBERED = 256;
    private static final String NOTE_CLASS = "com.facebook.presence.api.model.Note";

    /** The length asked for each song address seen on a note, the oldest dropped first. */
    private static final Map<String, Integer> lengths = Collections.synchronizedMap(new LinkedHashMap<String, Integer>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Integer> eldest) {
            return size() > REMEMBERED;
        }
    });

    /** Messenger 588.1.0.66.98's sent note model (LX/Ld0): its type and text fields, read from that build's dex. */
    private static final String MODEL_TYPE_FIELD = "A02";
    private static final String MODEL_TEXT_FIELD = "A0J";

    /**
     * Called from Messenger's code right before the note's model is sent: adds the picked length's marker to its text.
     * Only a music note is tagged, found by its constant's name (MUSIC_ONLY or MUSIC_AND_TEXT on 588.1.0.66.98).
     */
    public static void onPost(Object model) {
        try {
            boolean on = Settings.musicNoteLength();
            if (!on || model == null) {
                return;
            }
            Field typeField = model.getClass().getDeclaredField(MODEL_TYPE_FIELD);
            typeField.setAccessible(true);
            Object type = typeField.get(model);
            String name = type instanceof Enum ? ((Enum<?>) type).name() : String.valueOf(type);
            if (!(type instanceof Enum) || !name.startsWith("MUSIC")) {
                return;
            }
            Field textField = model.getClass().getDeclaredField(MODEL_TEXT_FIELD);
            textField.setAccessible(true);
            String text = (String) textField.get(model);
            String tagged = tag(text, picked());
            textField.set(model, tagged);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            Settings.hookFailed(KEY, "Can't set the music note length", error);
        }
    }

    /** Called from Messenger's code as a viewer screen is built for a received note: keeps the length its text asks for. */
    public static void remember(Object note) {
        try {
            if (!Settings.musicNoteLength() || note == null) return;
            String song = field(note, NOTE_SONG_FIELD);
            if (song == null || song.isEmpty()) return;
            int length = lengthOf(field(note, NOTE_TEXT_FIELD), 0);
            if (length == 0) lengths.remove(song);
            else lengths.put(song, length);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            Settings.hookFailed(KEY, "Can't read the music note length", error);
        }
    }

    /**
     * Called from Messenger's code right before a viewer screen's clip component stores its clip length, which is also
     * the delay of the timer that pauses the song: how long this component plays in milliseconds, which is [STOCK_MS]
     * unless the note it shows asked more.
     */
    public static long lengthOfCard(Object card) {
        try {
            if (!Settings.musicNoteLength() || card == null) return STOCK_MS;
            String song = field(card, CARD_SONG_FIELD);
            if (song == null || song.isEmpty()) return STOCK_MS;
            Integer asked = lengths.get(song);
            return asked == null ? STOCK_MS : asked;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            Settings.hookFailed(KEY, "Can't apply the music note length", error);
            return STOCK_MS;
        }
    }

    /**
     * Called from Messenger's code right before the note screen schedules the Timer that pauses the song: the length the
     * screen's own note asks for in milliseconds, or [STOCK_MS].
     */
    public static long lengthOfScreen(Object screen) {
        int length = screenLength(screen);
        trace("MN5 stop timer", "used=" + length + "ms");
        return length;
    }

    /** Called from Messenger's code as the note screen builds its progress ring: how long the ring takes to fill. */
    public static int ringOfScreen(Object screen) {
        int length = screenLength(screen);
        trace("MN6 ring", "used=" + length + "ms");
        return length;
    }

    private static int screenLength(Object screen) {
        try {
            if (!Settings.musicNoteLength() || screen == null) return STOCK_MS;
            for (Field field : screen.getClass().getDeclaredFields()) {
                if (!NOTE_CLASS.equals(field.getType().getName())) continue;
                field.setAccessible(true);
                Object note = field.get(screen);
                return note == null ? STOCK_MS : lengthOf(field(note, NOTE_TEXT_FIELD), STOCK_MS);
            }
            return STOCK_MS;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            Settings.hookFailed(KEY, "Can't apply the music note length", error);
            return STOCK_MS;
        }
    }

    /** Called from Messenger's code as a clip is built: how long it plays, which is [stock] unless this song's note asked more. */
    public static int lengthFor(String song, int stock) {
        try {
            if (!Settings.musicNoteLength() || song == null) return stock;
            Integer asked = lengths.get(song);
            return asked == null ? stock : asked;
        } catch (RuntimeException | LinkageError error) {
            Settings.hookFailed(KEY, "Can't apply the music note length", error);
            return stock;
        }
    }

    private static String field(Object note, String name) throws ReflectiveOperationException {
        Field field = note.getClass().getDeclaredField(name);
        field.setAccessible(true);
        Object value = field.get(note);
        return value instanceof String ? (String) value : null;
    }
}
