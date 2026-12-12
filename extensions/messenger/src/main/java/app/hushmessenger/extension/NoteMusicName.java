package app.hushmessenger.extension;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.InputType;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Note music name. When you post a music note, a popup asks which title and artist to show. The song is chosen by its id,
 * which isn't touched, so it plays as before.
 *
 * Messenger 588.1.0.66.98 builds the note's text as "🎵 " + title + " · " + artist from the song's two name fields, and
 * sends those same two fields with the song. Both are read from the song object at the post tap, so the popup writes the
 * names into that object and then lets the post run as it was. Whether the server keeps the names as sent, and whether
 * another person's Messenger draws the sent names rather than the song's own, is not verified.
 *
 * The patch passes the post callback and the names of the fields it reads, as "fragment|music|title|artist|post":
 * the callback's field holding the New note screen, that screen's song field, the song's title field, the song's artist
 * field and the callback's post method. Every Messenger name was read from 588.1.0.66.98's dex.
 */
public final class NoteMusicName {
    static final String KEY = "note_music_name";
    static final int MAX_LENGTH = 100;

    /** The callback whose next post call goes straight through, because the popup is what asked for it. */
    private static Object proceeding;

    private NoteMusicName() {
    }

    // ---- rules, pure so they can be checked without Messenger

    /** What the popup's text is after it is tidied: no line breaks, no padding, at most [MAX_LENGTH] characters. */
    static String clean(String typed) {
        if (typed == null) return "";
        String flat = typed.replace('\n', ' ').replace('\r', ' ').trim();
        return flat.length() > MAX_LENGTH ? flat.substring(0, MAX_LENGTH).trim() : flat;
    }

    /** The name to send: what was typed, or the song's own when nothing is typed. */
    static String chosen(String typed, String original) {
        String text = clean(typed);
        return text.isEmpty() ? original : text;
    }

    /** The five names the patch passed, or null when it didn't pass five. */
    static String[] parseLayout(String layout) {
        if (layout == null) return null;
        String[] parts = layout.split("\\|", -1);
        if (parts.length != 5) return null;
        for (String part : parts) if (part.isEmpty()) return null;
        return parts;
    }

    // ---- hook, public since the call comes from Messenger's code

    /** At the start of the post tap. True means the tap is held back and the popup decides; false means post as usual. */
    public static boolean beforePost(Object callback, String layout) {
        try {
            if (callback == null || !Settings.enabled(KEY)) return false;
            if (proceeding == callback) {
                proceeding = null;
                return false;
            }
            String[] names = parseLayout(layout);
            if (names == null) throw new IllegalStateException("Unexpected layout " + layout);
            Object screen = field(callback.getClass(), names[0]).get(callback);
            if (screen == null) return false;
            Object song = field(screen.getClass(), names[1]).get(screen);
            if (song == null) return false;
            Field title = field(song.getClass(), names[2]);
            Field artist = field(song.getClass(), names[3]);
            Activity activity = activityOf(screen);
            if (activity == null || activity.isFinishing()) return false;
            ask(activity, callback, names[4], song, title, artist);
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            Settings.hookFailed(KEY, "Can't ask for the song name", error);
            return false;
        }
    }

    private static void ask(Activity activity, Object callback, String post, Object song, Field title, Field artist)
        throws ReflectiveOperationException {
        SettingsText text = new SettingsText(activity);
        String realTitle = (String) title.get(song);
        String realArtist = (String) artist.get(song);
        LinearLayout form = new LinearLayout(activity);
        form.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(20 * activity.getResources().getDisplayMetrics().density);
        form.setPadding(pad, pad / 2, pad, 0);
        TextView help = new TextView(activity);
        help.setText(text.get("note_music_name_help"));
        form.addView(help, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        EditText titleBox = box(activity, text.get("note_music_name_title"), realTitle);
        EditText artistBox = box(activity, text.get("note_music_name_artist"), realArtist);
        form.addView(titleBox);
        form.addView(artistBox);
        new AlertDialog.Builder(activity)
            .setTitle(text.get("note_music_name_popup"))
            .setView(form)
            .setPositiveButton(text.get("note_music_name_post"), (dialog, which) -> {
                try {
                    title.set(song, chosen(titleBox.getText().toString(), realTitle));
                    artist.set(song, chosen(artistBox.getText().toString(), realArtist));
                    proceeding = callback;
                    Method method = callback.getClass().getMethod(post);
                    method.invoke(callback);
                } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                    proceeding = null;
                    Settings.hookFailed(KEY, "Can't post with the song name", error);
                }
            })
            .setNegativeButton(text.get("note_music_name_cancel"), null)
            .show();
    }

    private static EditText box(Activity activity, String hint, String value) {
        EditText box = new EditText(activity);
        box.setHint(hint);
        box.setSingleLine(true);
        box.setInputType(InputType.TYPE_CLASS_TEXT);
        box.setText(value == null ? "" : value);
        box.setSelectAllOnFocus(true);
        return box;
    }

    private static Activity activityOf(Object screen) throws ReflectiveOperationException {
        Object activity = screen.getClass().getMethod("getActivity").invoke(screen);
        return activity instanceof Activity ? (Activity) activity : null;
    }

    private static Field field(Class<?> owner, String name) throws NoSuchFieldException {
        for (Class<?> at = owner; at != null && at != Object.class; at = at.getSuperclass()) {
            try {
                Field found = at.getDeclaredField(name);
                found.setAccessible(true);
                return found;
            } catch (NoSuchFieldException next) {
                // keep looking up the class chain
            }
        }
        throw new NoSuchFieldException(owner.getName() + "." + name);
    }
}
