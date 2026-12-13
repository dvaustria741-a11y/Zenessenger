package app.hushmessenger.extension;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Note bubble. Your own gradient, direction, text color and a moving look for the bubble above your picture in Notes.
 *
 * Sending: the note's model, handed here right before Messenger sends it (the repository call in createNote), gets a
 * NotePresentation whose bubble style holds the picked colors. Messenger 588.1.0.66.98 sends that presentation to the
 * server on both of its send paths and draws it in LX/4ap as a static LinearGradient, but only for viewers whose account
 * has the presentation flag on; whether the server keeps arbitrary colors for an ordinary account is not verified.
 *
 * Animation: carried in the text color's alpha (see NoteBubbleStyle), drawn only by a viewer who runs this patch, by
 * moving a mirrored copy of the gradient on every draw of LX/4ap.
 *
 * Every Messenger name below was read from 588.1.0.66.98's dex.
 */
public final class NoteBubble {
    static final String KEY = "note_bubble";
    static final String COLORS = "note_bubble_colors";
    static final String DIRECTION = "note_bubble_direction";
    static final String TEXT = "note_bubble_text";
    static final String ANIMATE = "note_bubble_animate";
    /** What the last post did with the bubble, in words: shown in the editor so a note without a bubble says why. */
    static final String LAST_POST = "note_bubble_last_post";

    private static final String PRESENTATION_CLASS = "com.facebook.presence.note.presentation.models.NotePresentation";
    private static final String STYLE_CLASS = "com.facebook.presence.note.presentation.models.NoteBubbleStyle";
    /** NoteBubbleStyle's fields: direction (Integer), text color (Integer) and colors (List of Integer). Its constructor is (text color, direction, colors). */
    private static final String STYLE_DIRECTION = "A00";
    private static final String STYLE_TEXT = "A01";
    private static final String STYLE_COLORS = "A02";

    /**
     * The editor button is one more round button in the row Messenger draws under the picture (music, GIF, emoji): the same
     * 36 dp disc and color, one 52 dp step after the last of them. Messenger draws that row itself and gives no view to
     * anchor to, so the row's height is read off the picture above it, else off the text box, else off the screen. The
     * numbers come from a 1080 px wide screenshot of the screen at 2.75 density and are not checked on other screens.
     */
    private static final int BUTTON_SIZE_DP = 36;
    private static final int ROW_STEP_DP = 52;
    private static final int DISC_COLOR = 0xFF191919;
    private static final int ROW_BELOW_PICTURE_DP = 34;
    private static final int ROW_BELOW_TEXT_DP = 135;
    private static final float ROW_SCREEN_FRACTION = 0.576f;
    private static final int PICTURE_MIN_DP = 88;
    private static final int PICTURE_MAX_DP = 118;
    private static final long SEARCH_EVERY_MS = 400;
    private static final int SEARCH_LIMIT = 4000;
    private static final String BUTTON_TAG = "hush_note_bubble_button";
    private static final String STICKER_TAG = "hush_note_sticker_button";

    private NoteBubble() {
    }

    private static SharedPreferences prefs() {
        return Settings.preferences;
    }

    private static String saved(String key) {
        SharedPreferences prefs = prefs();
        return prefs == null ? null : prefs.getString(key, null);
    }

    /** The colors the user saved, or null while nothing valid is saved. */
    static int[] savedColors() {
        return NoteBubbleStyle.parseColors(saved(COLORS));
    }

    static boolean savedAnimate() {
        SharedPreferences prefs = prefs();
        return prefs != null && prefs.getBoolean(ANIMATE, false);
    }

    // ---------------------------------------------------------------------------------------------------- sending

    /** Called from Messenger's code right before the note model is sent: swaps in a presentation with the picked bubble. */
    public static void onPost(Object model) {
        try {
            if (model == null || !Settings.noteBubble()) return;
            int[] colors = savedColors();
            boolean stickers = NoteSticker.any();
            if (colors == null && !stickers) {
                failed("no colors are saved, open the bubble editor and tap Save");
                return;
            }
            Field slot = fieldOfType(model.getClass(), PRESENTATION_CLASS);
            if (slot == null) {
                failed("the note model " + model.getClass().getSimpleName() + " has no NotePresentation field; its fields are "
                    + fieldTypes(model.getClass()));
                return;
            }
            ClassLoader loader = model.getClass().getClassLoader();
            Object current = slot.get(model);
            Object presentation = current;
            if (colors != null) presentation = withStyle(loader, current, newStyle(loader, colors));
            if (stickers) presentation = withStickers(loader, presentation);
            slot.set(model, presentation);
            record("Attached to the last note: " + (colors == null ? "no colors" : NoteBubbleStyle.formatColors(colors))
                + (stickers ? " and stickers" : "") + " at " + now()
                + (current == null ? " (the note had no presentation of its own; Messenger's defaults were used where it has them; "
                    + "the other presentation fields are " + presentationFields(loader) + ")"
                    : " (kept the note's own presentation settings)"));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            failed("could not build it (" + error.getClass().getSimpleName() + ")");
            Settings.hookFailed(KEY, "Can't set the note bubble", error);
        }
    }

    private static String presentationFields(ClassLoader loader) {
        try {
            Class<?> type = Class.forName(PRESENTATION_CLASS, false, loader);
            StringBuilder out = new StringBuilder();
            for (Constructor<?> candidate : type.getConstructors()) {
                Class<?>[] params = candidate.getParameterTypes();
                if (params.length != 6 || !params[0].getName().equals(STYLE_CLASS)) continue;
                for (int i = 1; i < params.length; i++) out.append(i > 1 ? ", " : "").append(params[i].getSimpleName());
            }
            return out.length() == 0 ? "unknown" : out.toString();
        } catch (ReflectiveOperationException | LinkageError error) {
            return "unknown";
        }
    }

    private static String now() {
        return new SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(new Date());
    }

    private static void record(String text) {
        SharedPreferences prefs = prefs();
        if (prefs != null) prefs.edit().putString(LAST_POST, text).apply();
    }

    /** Records why a post went out without the bubble and says so on screen: this runs on a coroutine thread, so the toast hops to the main one. */
    private static void failed(String why) {
        record("Not attached at " + now() + ": " + why);
        Context context = Settings.appContext;
        if (context == null) return;
        String shown = "Note bubble not attached: " + (why.length() > 140 ? why.substring(0, 140) : why);
        new Handler(Looper.getMainLooper()).post(() -> Toast.makeText(context, shown, Toast.LENGTH_LONG).show());
    }

    private static String fieldTypes(Class<?> owner) {
        StringBuilder out = new StringBuilder();
        int shown = 0;
        for (Class<?> type = owner; type != null && type != Object.class && shown < 12; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) || shown >= 12) continue;
                if (shown++ > 0) out.append(", ");
                out.append(field.getType().getSimpleName());
            }
        }
        return out.length() == 0 ? "none" : out.toString();
    }

    private static Object newStyle(ClassLoader loader, int[] colors) throws ReflectiveOperationException {
        boolean animate = savedAnimate();
        Integer direction = NoteBubbleStyle.direction(saved(DIRECTION));
        Integer text = NoteBubbleStyle.textColor(saved(TEXT), colors, animate);
        List<Integer> list = new ArrayList<>();
        for (int color : colors) list.add(color);
        Class<?> type = Class.forName(STYLE_CLASS, false, loader);
        Constructor<?> constructor = type.getConstructor(Integer.class, Integer.class, List.class);
        // The constructor takes the text color first and the direction second (the parcel creator calls it that way, and the
        // send path stores the first into A01 and the second into A00), the reverse of how the fields are numbered.
        return constructor.newInstance(text, direction, Collections.unmodifiableList(list));
    }

    /** A copy of the note's presentation with the bubble style replaced, or a new one holding only the style. */
    private static Object withStyle(ClassLoader loader, Object current, Object style) throws ReflectiveOperationException {
        Class<?> type = Class.forName(PRESENTATION_CLASS, false, loader);
        Constructor<?> constructor = null;
        for (Constructor<?> candidate : type.getConstructors()) {
            Class<?>[] params = candidate.getParameterTypes();
            if (params.length == 6 && params[0].getName().equals(STYLE_CLASS)) constructor = candidate;
        }
        if (constructor == null) throw new NoSuchMethodException(PRESENTATION_CLASS + " constructor");
        Class<?>[] params = constructor.getParameterTypes();
        Object[] args = new Object[params.length];
        args[0] = style;
        for (int i = 1; i < params.length; i++) {
            if (current == null) {
                // A note with no presentation yet: a primitive parameter can't take null, so it gets its zero value.
                args[i] = params[i].isPrimitive() ? Array.get(Array.newInstance(params[i], 1), 0) : null;
                continue;
            }
            Field field = type.getDeclaredField("A0" + i);
            if (field.getType() != params[i]) throw new NoSuchFieldException("A0" + i + " is not " + params[i].getName());
            field.setAccessible(true);
            args[i] = field.get(current);
        }
        if (current == null) {
            Object made = withDefaults(type, params.length, args);
            if (made != null) return made;
        }
        return constructor.newInstance(args);
    }

    /** A copy of the presentation with the saved stickers in its small and standard decoration slots. */
    private static Object withStickers(ClassLoader loader, Object current) throws ReflectiveOperationException {
        Class<?> type = Class.forName(PRESENTATION_CLASS, false, loader);
        // Messenger's send code reads the bubble style without a null check, so a presentation always carries one.
        if (current == null) {
            Class<?> styleType = Class.forName(STYLE_CLASS, false, loader);
            Object plain = styleType.getConstructor(Integer.class, Integer.class, List.class)
                .newInstance(null, null, Collections.emptyList());
            current = withStyle(loader, null, plain);
        }
        Object[] stickers = NoteSticker.decorations(loader);
        for (Constructor<?> candidate : type.getConstructors()) {
            Class<?>[] params = candidate.getParameterTypes();
            if (params.length != 6 || !params[0].getName().equals(STYLE_CLASS)) continue;
            Object[] args = new Object[6];
            for (int i = 0; i < 6; i++) args[i] = read(current, "A0" + i);
            // A02 is the small decoration and A03 the standard one.
            if (stickers[0] != null) args[2] = stickers[0];
            if (stickers[1] != null) args[3] = stickers[1];
            return candidate.newInstance(args);
        }
        throw new NoSuchMethodException(PRESENTATION_CLASS + " constructor");
    }

    /**
     * Kotlin's own "use the declared defaults" constructor: the same parameters, then an int saying which ones to default,
     * then a marker. Asking it to default every parameter after the style gives Messenger's real default values instead of
     * nulls it may not expect. Null when the class has no such constructor or it refuses, and the caller falls back.
     */
    private static Object withDefaults(Class<?> type, int count, Object[] args) {
        for (Constructor<?> candidate : type.getConstructors()) {
            Class<?>[] params = candidate.getParameterTypes();
            if (params.length != count + 2 || !params[0].getName().equals(STYLE_CLASS) || params[count] != int.class
                || !params[count + 1].getName().endsWith("DefaultConstructorMarker")) continue;
            Object[] all = new Object[count + 2];
            System.arraycopy(args, 0, all, 0, count);
            all[count] = ((1 << count) - 1) & ~1;
            try {
                return candidate.newInstance(all);
            } catch (ReflectiveOperationException | RuntimeException error) {
                return null;
            }
        }
        return null;
    }

    private static Field fieldOfType(Class<?> owner, String typeName) {
        for (Class<?> type = owner; type != null && type != Object.class; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers()) && field.getType().getName().equals(typeName)) {
                    field.setAccessible(true);
                    return field;
                }
            }
        }
        return null;
    }

    // --------------------------------------------------------------------------------------------------- drawing

    private static final class Moving {
        Paint paint;
        LinearGradient shader;
        final Rect bounds = new Rect();
        final Matrix matrix = new Matrix();
        float[] unit;
        float length;
    }

    private static final Map<Drawable, Moving> MOVING = Collections.synchronizedMap(new WeakHashMap<Drawable, Moving>());
    private static Field styleField;
    private static List<Field> paintFields;

    /** Called from Messenger's code at the start of the bubble drawable's draw: moves the gradient when the style asks for it. */
    public static void beforeDraw(Object self) {
        try {
            if (!(self instanceof Drawable) || !Settings.running()) return;
            Drawable drawable = (Drawable) self;
            Object style = styleOf(drawable);
            if (style == null) return;
            Integer text = (Integer) read(style, STYLE_TEXT);
            if (text == null || !NoteBubbleStyle.isAnimated(text)) return;
            Rect bounds = drawable.getBounds();
            if (bounds.width() <= 0 || bounds.height() <= 0) return;
            Paint fill = fillPaint(drawable);
            if (fill == null) return;
            Moving moving = MOVING.get(drawable);
            if (moving == null || moving.paint != fill || fill.getShader() != moving.shader || !moving.bounds.equals(bounds)) {
                moving = build(style, fill, bounds);
                if (moving == null) return;
                MOVING.put(drawable, moving);
            }
            float shift = NoteBubbleStyle.offset(System.currentTimeMillis(), NoteBubbleStyle.PERIOD_MS, moving.length);
            moving.matrix.setTranslate(moving.unit[0] * shift, moving.unit[1] * shift);
            moving.shader.setLocalMatrix(moving.matrix);
            drawable.invalidateSelf();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            Settings.hookFailed(KEY, "Can't animate the note bubble", error);
        }
    }

    private static Moving build(Object style, Paint fill, Rect bounds) throws ReflectiveOperationException {
        Object listed = read(style, STYLE_COLORS);
        if (!(listed instanceof List)) return null;
        List<?> list = (List<?>) listed;
        if (list.size() < NoteBubbleStyle.MIN_COLORS) return null;
        int[] colors = new int[list.size()];
        for (int i = 0; i < colors.length; i++) {
            if (!(list.get(i) instanceof Integer)) return null;
            colors[i] = (Integer) list.get(i);
        }
        Integer code = (Integer) read(style, STYLE_DIRECTION);
        float[] line = NoteBubbleStyle.line(code == null ? NoteBubbleStyle.DEFAULT_DIRECTION : code);
        float x0 = bounds.left + line[0] * bounds.width();
        float y0 = bounds.top + line[1] * bounds.height();
        float x1 = bounds.left + line[2] * bounds.width();
        float y1 = bounds.top + line[3] * bounds.height();
        float dx = x1 - x0, dy = y1 - y0;
        float length = (float) Math.sqrt(dx * dx + dy * dy);
        if (length <= 0f) return null;
        Moving moving = new Moving();
        moving.paint = fill;
        moving.shader = new LinearGradient(x0, y0, x1, y1, colors, null, Shader.TileMode.MIRROR);
        moving.bounds.set(bounds);
        moving.unit = new float[] {dx / length, dy / length};
        moving.length = length;
        fill.setShader(moving.shader);
        return moving;
    }

    private static Object styleOf(Drawable drawable) throws ReflectiveOperationException {
        Field field = styleField;
        if (field == null || field.getDeclaringClass() != drawable.getClass()) {
            field = fieldOfType(drawable.getClass(), STYLE_CLASS);
            if (field == null) return null;
            styleField = field;
        }
        return field.get(drawable);
    }

    /** The drawable's fill paint: the one whose shader is the stock gradient, or the one this class put there. */
    private static Paint fillPaint(Drawable drawable) throws ReflectiveOperationException {
        List<Field> fields = paintFields;
        if (fields == null || fields.isEmpty() || fields.get(0).getDeclaringClass() != drawable.getClass()) {
            fields = new ArrayList<>();
            for (Field field : drawable.getClass().getDeclaredFields()) {
                if (field.getType() == Paint.class) {
                    field.setAccessible(true);
                    fields.add(field);
                }
            }
            paintFields = fields;
        }
        for (Field field : fields) {
            Paint paint = (Paint) field.get(drawable);
            if (paint != null && paint.getShader() instanceof LinearGradient) return paint;
        }
        return null;
    }

    private static Object read(Object owner, String name) throws ReflectiveOperationException {
        Field field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }

    // -------------------------------------------------------------------------------------------- New note button

    /** Called from Messenger's code as the New note screen's view is created: adds the button that opens the bubble editor. */
    public static void onNoteScreen(View root) {
        try {
            if (root == null || !Settings.noteBubble()) return;
            root.post(() -> attach(root));
        } catch (RuntimeException | LinkageError error) {
            Settings.hookFailed(KEY, "Can't add the note bubble button", error);
        }
    }

    private static void attach(View root) {
        try {
            Activity activity = activityOf(root.getContext());
            if (activity == null || !root.isAttachedToWindow()) return;
            // Always the window's own content frame: it sits above the screen, so nothing inside the screen can take the tap.
            ViewGroup host = activity.findViewById(android.R.id.content);
            if (host == null || host.findViewWithTag(BUTTON_TAG) != null) return;
            float density = activity.getResources().getDisplayMetrics().density;
            TextView button = new TextView(activity);
            button.setTag(BUTTON_TAG);
            button.setText("Aa");
            button.setTextColor(0xFFFFFFFF);
            button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            button.setGravity(Gravity.CENTER);
            button.setIncludeFontPadding(false);
            button.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            android.graphics.drawable.GradientDrawable disc = new android.graphics.drawable.GradientDrawable();
            disc.setShape(android.graphics.drawable.GradientDrawable.OVAL);
            disc.setColor(DISC_COLOR);
            button.setBackground(disc);
            button.setContentDescription("Edit note bubble");
            button.setClickable(true);
            button.setFocusable(true);
            button.setOnClickListener(clicked -> open(activity));
            int size = Math.round(BUTTON_SIZE_DP * density);
            host.addView(button, new FrameLayout.LayoutParams(size, size, Gravity.TOP | Gravity.START));
            button.setElevation(8 * density);
            // The sticker button: one more disc, one step after the Aa button.
            TextView sticker = new TextView(activity);
            sticker.setTag(STICKER_TAG);
            sticker.setText("\u2605");
            sticker.setTextColor(0xFFFFFFFF);
            sticker.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            sticker.setGravity(Gravity.CENTER);
            sticker.setIncludeFontPadding(false);
            sticker.setBackground(disc.getConstantState().newDrawable());
            sticker.setContentDescription("Edit note stickers");
            sticker.setOnClickListener(clicked -> NoteSticker.open(activity));
            host.addView(sticker, new FrameLayout.LayoutParams(size, size, Gravity.TOP | Gravity.START));
            sticker.setElevation(8 * density);
            Anchor anchor = new Anchor();
            // The button belongs to the New note screen: it hides while another screen sits over it, follows the row when
            // the keyboard or a longer note moves it, and goes with the screen.
            ViewTreeObserver.OnPreDrawListener follow = () -> {
                button.setVisibility(onTop(host, root, button) ? View.VISIBLE : View.GONE);
                place(host, root, button, anchor, density);
                sticker.setVisibility(button.getVisibility());
                float x = button.getTranslationX() + ROW_STEP_DP * density;
                if (sticker.getTranslationX() != x) sticker.setTranslationX(x);
                if (sticker.getTranslationY() != button.getTranslationY()) sticker.setTranslationY(button.getTranslationY());
                return true;
            };
            host.getViewTreeObserver().addOnPreDrawListener(follow);
            root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override public void onViewAttachedToWindow(View view) { }

                @Override public void onViewDetachedFromWindow(View view) {
                    host.removeView(button);
                    host.removeView(sticker);
                    if (host.getViewTreeObserver().isAlive()) host.getViewTreeObserver().removeOnPreDrawListener(follow);
                    root.removeOnAttachStateChangeListener(this);
                }
            });
        } catch (RuntimeException | LinkageError error) {
            Settings.hookFailed(KEY, "Can't add the note bubble button", error);
        }
    }

    /** What the button is positioned from, found again when it leaves the screen. */
    private static final class Anchor {
        View view;
        boolean picture;
        long searchedAt;
    }

    /** Puts the button one step after the stock row, at the row's height. Cheap: a search runs at most every 400 ms. */
    private static void place(ViewGroup host, View root, View button, Anchor anchor, float density) {
        try {
            int width = host.getWidth();
            int height = host.getHeight();
            if (width <= 0 || height <= 0) return;
            int[] hostAt = new int[2];
            host.getLocationOnScreen(hostAt);
            boolean usable = anchor.view != null && anchor.view.isAttachedToWindow() && anchor.view.getHeight() > 0;
            long now = SystemClock.uptimeMillis();
            if (!usable && now - anchor.searchedAt >= SEARCH_EVERY_MS) {
                anchor.searchedAt = now;
                View picture = findPicture(root, density, width, height, hostAt);
                anchor.picture = picture != null;
                anchor.view = picture != null ? picture : findTextBox(root);
                usable = anchor.view != null;
            }
            float centerY = height * ROW_SCREEN_FRACTION;
            if (usable) {
                int[] at = new int[2];
                anchor.view.getLocationOnScreen(at);
                float bottom = at[1] - hostAt[1] + anchor.view.getHeight();
                centerY = bottom + (anchor.picture ? ROW_BELOW_PICTURE_DP : ROW_BELOW_TEXT_DP) * density;
            }
            float centerX = width / 2f + 2 * ROW_STEP_DP * density;
            float half = BUTTON_SIZE_DP * density / 2f;
            if (button.getTranslationX() != centerX - half) button.setTranslationX(centerX - half);
            if (button.getTranslationY() != centerY - half) button.setTranslationY(centerY - half);
        } catch (RuntimeException error) {
            Settings.hookFailed(KEY, "Can't place the note bubble button", error);
        }
    }

    /** The round picture above the row: a roughly square view of about 100 dp, centered across and in the middle of the screen. */
    private static View findPicture(View root, float density, int width, int height, int[] hostAt) {
        int[] budget = {SEARCH_LIMIT};
        return search(root, budget, view -> {
            int w = view.getWidth();
            int h = view.getHeight();
            if (w < PICTURE_MIN_DP * density || w > PICTURE_MAX_DP * density || Math.abs(w - h) > 4 * density) return false;
            int[] at = new int[2];
            view.getLocationOnScreen(at);
            float centerX = at[0] - hostAt[0] + w / 2f;
            float centerY = at[1] - hostAt[1] + h / 2f;
            return Math.abs(centerX - width / 2f) <= 14 * density && centerY >= height * 0.3f && centerY <= height * 0.7f;
        });
    }

    private static View findTextBox(View root) {
        int[] budget = {SEARCH_LIMIT};
        return search(root, budget, view -> view instanceof EditText && view.getWidth() > 0 && view.getHeight() > 0);
    }

    private interface Match {
        boolean test(View view);
    }

    /** The first visible view under start that matches, looking at no more than the budget's worth of views. */
    private static View search(View start, int[] budget, Match match) {
        if (start == null || start.getVisibility() != View.VISIBLE || budget[0]-- <= 0) return null;
        if (match.test(start)) return start;
        if (start instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) start;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = search(group.getChildAt(i), budget, match);
                if (found != null) return found;
            }
        }
        return null;
    }

    /** Whether nothing visible sits over the screen's branch of the host. A screen outside the host counts as on top. */
    private static boolean onTop(ViewGroup host, View root, View button) {
        View branch = root;
        while (branch.getParent() != host && branch.getParent() instanceof View) branch = (View) branch.getParent();
        if (branch.getParent() != host) return true;
        for (int i = host.indexOfChild(branch) + 1; i < host.getChildCount(); i++) {
            View above = host.getChildAt(i);
            if (above != button && !STICKER_TAG.equals(above.getTag()) && above.getVisibility() == View.VISIBLE) return false;
        }
        return true;
    }

    /** Opens the editor, and says on screen why when it can't: a tap that does nothing hides which step failed. */
    private static void open(Activity activity) {
        try {
            Intent intent = new Intent().setClassName(activity.getPackageName(), NoteBubbleActivity.class.getName());
            if (activity.getPackageManager().resolveActivity(intent, 0) == null) {
                Toast.makeText(activity, "The bubble editor isn't in this install", Toast.LENGTH_LONG).show();
                return;
            }
            activity.startActivity(intent);
        } catch (RuntimeException | LinkageError error) {
            Toast.makeText(activity, "Can't open the bubble editor: " + error.getClass().getSimpleName(), Toast.LENGTH_LONG).show();
            Settings.hookFailed(KEY, "Can't open the note bubble editor", error);
        }
    }

    private static Activity activityOf(Context context) {
        while (context instanceof ContextWrapper) {
            if (context instanceof Activity) return (Activity) context;
            context = ((ContextWrapper) context).getBaseContext();
        }
        return null;
    }
}
