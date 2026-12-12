package app.hushmessenger.extension;

import android.content.SharedPreferences;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Note avatar ring. The colors of the ring around your picture on a note.
 *
 * Sending: the note's model, handed here right before Messenger sends it (the repository call in createNote), gets a
 * NotePresentation whose profile style holds the picked colors. Messenger 588.1.0.66.98 writes that profile style into the
 * presentation it sends as "note_user_profile_style": {"bg_colors": [...]}. Like the bubble, whether the server keeps
 * colors it didn't offer, and whether another person's Messenger draws them, is not verified.
 *
 * Every Messenger name below was read from 588.1.0.66.98's dex.
 */
public final class NoteRing {
    static final String KEY = "note_ring";
    static final String COLORS = "note_ring_colors";
    /** What the last post did with the ring, in words: shown under the row so a note without a ring says why. */
    static final String LAST_POST = "note_ring_last_post";

    private static final String PRESENTATION_CLASS = "com.facebook.presence.note.presentation.models.NotePresentation";
    private static final String PROFILE_CLASS = "com.facebook.presence.note.presentation.models.NoteUserProfileStyle";
    /** NotePresentation's constructor takes the profile style as its fifth argument, A04. */
    private static final int PROFILE_ARGUMENT = 4;

    private NoteRing() {
    }

    /** The ring colors the user saved, or the bubble's own colors while none are saved, or null. */
    static int[] colors() {
        SharedPreferences prefs = Settings.preferences;
        int[] own = prefs == null ? null : NoteBubbleStyle.parseColors(prefs.getString(COLORS, null));
        return own != null ? own : Settings.noteBubble() ? NoteBubble.savedColors() : null;
    }

    /**
     * Called from Messenger's note presentation switch (the check the ring and bubble are drawn and parsed behind). True while the
     * ring is on, so this phone draws what it sends; false hands the answer back to Messenger.
     */
    public static boolean presentationOn() {
        try {
            return Settings.enabled(KEY);
        } catch (RuntimeException | LinkageError error) {
            return false;
        }
    }

    /** Called from Messenger's code right before the note model is sent: swaps in a presentation with the picked ring. */
    public static void onPost(Object model) {
        try {
            if (model == null || !Settings.enabled(KEY)) return;
            int[] colors = colors();
            if (colors == null) {
                record("no ring colors are saved, open the ring row and tap Save");
                return;
            }
            Field slot = NoteBubble.fieldOfType(model.getClass(), PRESENTATION_CLASS);
            if (slot == null) {
                record("the note model has no NotePresentation field");
                return;
            }
            ClassLoader loader = model.getClass().getClassLoader();
            Object current = slot.get(model);
            slot.set(model, NoteBubble.withPart(loader, current, PROFILE_ARGUMENT, newStyle(loader, colors)));
            record("Attached to the last note: " + NoteBubbleStyle.formatColors(colors));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            record("could not build it (" + error.getClass().getSimpleName() + ")");
            Settings.hookFailed(KEY, "Can't set the note ring", error);
        }
    }

    private static Object newStyle(ClassLoader loader, int[] colors) throws ReflectiveOperationException {
        List<Integer> list = new ArrayList<>();
        for (int color : colors) list.add(color);
        Class<?> type = Class.forName(PROFILE_CLASS, false, loader);
        Constructor<?> constructor = type.getConstructor(List.class);
        return constructor.newInstance(Collections.unmodifiableList(list));
    }

    private static void record(String text) {
        SharedPreferences prefs = Settings.preferences;
        if (prefs != null) prefs.edit().putString(LAST_POST, text).apply();
    }
}
