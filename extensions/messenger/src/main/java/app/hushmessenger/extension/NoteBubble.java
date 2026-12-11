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
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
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

    /** Where the editor button sits on the New note screen: from the top in dp and from the right in screen fractions. */
    private static final int BUTTON_TOP_DP = 6;
    private static final float BUTTON_END_FRACTION = 0.21f;
    private static final int BUTTON_SIZE_DP = 44;
    private static final String BUTTON_TAG = "hush_note_bubble_button";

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
            if (colors == null) {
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
            Object style = newStyle(loader, colors);
            Object current = slot.get(model);
            slot.set(model, withStyle(loader, current, style));
            record("Attached to the last note: " + NoteBubbleStyle.formatColors(colors) + " at " + now()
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
            TextView button = new TextView(activity);
            button.setTag(BUTTON_TAG);
            button.setText("Aa");
            button.setTextColor(0xFFFFFFFF);
            button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            button.setGravity(Gravity.CENTER);
            button.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            android.graphics.drawable.GradientDrawable disc = new android.graphics.drawable.GradientDrawable();
            disc.setShape(android.graphics.drawable.GradientDrawable.OVAL);
            disc.setColor(0xFF2F3438);
            button.setBackground(disc);
            button.setContentDescription("Edit note bubble");
            button.setClickable(true);
            button.setFocusable(true);
            button.setOnClickListener(clicked -> open(activity));
            float density = activity.getResources().getDisplayMetrics().density;
            int size = Math.round(BUTTON_SIZE_DP * density);
            int width = activity.getResources().getDisplayMetrics().widthPixels;
            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(size, size, Gravity.TOP | Gravity.END);
            params.topMargin = Math.round(BUTTON_TOP_DP * density);
            params.rightMargin = Math.round(width * BUTTON_END_FRACTION);
            host.addView(button, params);
            button.setElevation(8 * density);
            // The button belongs to the New note screen: it hides while another screen sits over it and goes with it.
            ViewTreeObserver.OnPreDrawListener follow = () -> {
                button.setVisibility(onTop(host, root, button) ? View.VISIBLE : View.GONE);
                return true;
            };
            host.getViewTreeObserver().addOnPreDrawListener(follow);
            root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override public void onViewAttachedToWindow(View view) { }

                @Override public void onViewDetachedFromWindow(View view) {
                    host.removeView(button);
                    if (host.getViewTreeObserver().isAlive()) host.getViewTreeObserver().removeOnPreDrawListener(follow);
                    root.removeOnAttachStateChangeListener(this);
                }
            });
        } catch (RuntimeException | LinkageError error) {
            Settings.hookFailed(KEY, "Can't add the note bubble button", error);
        }
    }

    /** Whether nothing visible sits over the screen's branch of the host. A screen outside the host counts as on top. */
    private static boolean onTop(ViewGroup host, View root, View button) {
        View branch = root;
        while (branch.getParent() != host && branch.getParent() instanceof View) branch = (View) branch.getParent();
        if (branch.getParent() != host) return true;
        for (int i = host.indexOfChild(branch) + 1; i < host.getChildCount(); i++) {
            View above = host.getChildAt(i);
            if (above != button && above.getVisibility() == View.VISIBLE) return false;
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
