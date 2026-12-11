package app.hushmessenger.extension;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

/**
 * The full-screen note bubble editor, opened from the button on the New note screen: gradient colors (two to four),
 * direction, text color and animation, with a live preview. Saving writes the choices NoteBubble sends with the next note.
 */
public final class NoteBubbleActivity extends Activity {
    private static final int BACKGROUND = 0xFF000000;
    private static final int PANEL = 0xFF1C1E21;
    private static final int TEXT = 0xFFFFFFFF;
    private static final int MUTED = 0xFFA8ABB0;
    private static final int ACCENT = 0xFF0866FF;
    private static final int[] PALETTE = {
        0xFFFF5F6D, 0xFFFFC371, 0xFFF9D423, 0xFF43E97B, 0xFF38F9D7, 0xFF2575FC,
        0xFF6A11CB, 0xFFB721FF, 0xFFFF6FD8, 0xFFFFFFFF, 0xFF8E9AAF, 0xFF111111,
    };
    private static final String[] DIRECTION_LABELS = {"Top to bottom", "Top-left to bottom-right", "Bottom-left to top-right", "Left to right"};
    private static final String[] TEXT_LABELS = {"Automatic", "White", "Black"};

    private int[] colors = NoteBubbleStyle.DEFAULT_COLORS.clone();
    private int selected;
    private int direction = NoteBubbleStyle.DEFAULT_DIRECTION;
    private int textMode;
    private boolean animate;

    private PreviewView preview;
    private Switch useSwitch;
    private final View[] swatches = new View[NoteBubbleStyle.MAX_COLORS];
    private EditText hex;
    private boolean fillingHex;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        load();
        setContentView(build());
        refresh();
    }

    private void load() {
        SharedPreferences prefs = Settings.preferences;
        if (prefs == null) return;
        int[] saved = NoteBubbleStyle.parseColors(prefs.getString(NoteBubble.COLORS, null));
        if (saved != null) colors = saved;
        direction = NoteBubbleStyle.direction(prefs.getString(NoteBubble.DIRECTION, null));
        String text = prefs.getString(NoteBubble.TEXT, "");
        textMode = "FFFFFF".equalsIgnoreCase(text) ? 1 : "000000".equalsIgnoreCase(text) ? 2 : 0;
        animate = prefs.getBoolean(NoteBubble.ANIMATE, false);
    }

    private int dp(float value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics()));
    }

    private TextView label(String text, float sp, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        view.setTextColor(color);
        if (bold) view.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        return view;
    }

    private LinearLayout.LayoutParams row(int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(top);
        return params;
    }

    private View build() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(BACKGROUND);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(8), dp(8), dp(16), dp(8));
        Button close = new Button(this);
        close.setText("\u2715");
        close.setTextColor(TEXT);
        close.setBackgroundColor(0);
        close.setContentDescription("Close");
        close.setOnClickListener(clicked -> finish());
        bar.addView(close, new LinearLayout.LayoutParams(dp(52), dp(48)));
        TextView title = label("Note bubble", 20, TEXT, true);
        title.setGravity(Gravity.CENTER_VERTICAL);
        bar.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
        Button save = new Button(this);
        save.setText("Save");
        save.setTextColor(TEXT);
        GradientDrawable pill = new GradientDrawable();
        pill.setCornerRadius(dp(22));
        pill.setColor(ACCENT);
        save.setBackground(pill);
        save.setOnClickListener(clicked -> save());
        bar.addView(save, new LinearLayout.LayoutParams(dp(92), dp(44)));
        page.addView(bar, new LinearLayout.LayoutParams(-1, -2));

        ScrollView scroll = new ScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(16), dp(8), dp(16), dp(32));
        scroll.addView(content, new ViewGroup.LayoutParams(-1, -2));
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        preview = new PreviewView(this);
        content.addView(preview, new LinearLayout.LayoutParams(-1, dp(190)));
        SharedPreferences status = Settings.preferences;
        TextView lastPost = label(status == null ? "" : status.getString(NoteBubble.LAST_POST, "No note has been posted with a bubble yet."), 12, MUTED, false);
        content.addView(lastPost, row(4));

        Switch use = new Switch(this);
        useSwitch = use;
        use.setText("Use my bubble on new notes");
        use.setTextColor(TEXT);
        SharedPreferences prefs = Settings.preferences;
        use.setChecked(prefs != null && prefs.getBoolean(NoteBubble.KEY, false));
        use.setOnCheckedChangeListener((button, on) -> {
            SharedPreferences current = Settings.preferences;
            if (current != null) current.edit().putBoolean(NoteBubble.KEY, on).apply();
        });
        content.addView(use, row(12));
        TextView hint = label("Only the notes you post from now on change. People without HushMessenger see the colors when Facebook "
            + "allows it, never the animation.", 12, MUTED, false);
        content.addView(hint, row(4));

        content.addView(label("Colors", 16, TEXT, true), row(20));
        LinearLayout slots = new LinearLayout(this);
        slots.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < swatches.length; i++) {
            View swatch = new View(this);
            final int index = i;
            swatch.setOnClickListener(clicked -> {
                selected = index;
                refresh();
            });
            swatches[i] = swatch;
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(52), dp(52));
            params.rightMargin = dp(10);
            slots.addView(swatch, params);
        }
        content.addView(slots, row(8));

        LinearLayout counts = new LinearLayout(this);
        counts.setOrientation(LinearLayout.HORIZONTAL);
        Button add = new Button(this);
        add.setText("Add color");
        add.setOnClickListener(clicked -> addColor());
        Button remove = new Button(this);
        remove.setText("Remove color");
        remove.setOnClickListener(clicked -> removeColor());
        counts.addView(add, new LinearLayout.LayoutParams(0, -2, 1f));
        counts.addView(remove, new LinearLayout.LayoutParams(0, -2, 1f));
        content.addView(counts, row(8));

        hex = new EditText(this);
        hex.setHint("RRGGBB");
        hex.setTextColor(TEXT);
        hex.setHintTextColor(MUTED);
        hex.setSingleLine(true);
        hex.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        hex.setFilters(new InputFilter[] {new InputFilter.LengthFilter(7)});
        hex.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }

            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }

            @Override public void afterTextChanged(Editable s) {
                if (fillingHex) return;
                Integer color = NoteBubbleStyle.parseColor(s.toString());
                if (color == null || selected >= colors.length) return;
                colors[selected] = color;
                refreshSwatches();
                preview.invalidate();
            }
        });
        content.addView(hex, row(8));

        LinearLayout palette = new LinearLayout(this);
        palette.setOrientation(LinearLayout.VERTICAL);
        int perRow = 6;
        for (int start = 0; start < PALETTE.length; start += perRow) {
            LinearLayout line = new LinearLayout(this);
            line.setOrientation(LinearLayout.HORIZONTAL);
            for (int i = start; i < Math.min(PALETTE.length, start + perRow); i++) {
                final int color = PALETTE[i];
                View chip = new View(this);
                chip.setBackground(disc(color, 0));
                chip.setOnClickListener(clicked -> {
                    if (selected < colors.length) colors[selected] = color;
                    refresh();
                });
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(40), 1f);
                params.setMargins(dp(3), dp(3), dp(3), dp(3));
                line.addView(chip, params);
            }
            palette.addView(line, new LinearLayout.LayoutParams(-1, -2));
        }
        content.addView(palette, row(8));

        content.addView(label("Direction", 16, TEXT, true), row(20));
        RadioGroup directions = new RadioGroup(this);
        for (int i = 0; i < DIRECTION_LABELS.length; i++) {
            RadioButton choice = radio(DIRECTION_LABELS[i], i);
            directions.addView(choice);
        }
        directions.check(directions.getChildAt(direction).getId());
        directions.setOnCheckedChangeListener((group, id) -> {
            direction = group.indexOfChild(group.findViewById(id));
            preview.invalidate();
        });
        content.addView(directions, row(4));

        content.addView(label("Text color", 16, TEXT, true), row(20));
        RadioGroup texts = new RadioGroup(this);
        for (int i = 0; i < TEXT_LABELS.length; i++) texts.addView(radio(TEXT_LABELS[i], i));
        texts.check(texts.getChildAt(textMode).getId());
        texts.setOnCheckedChangeListener((group, id) -> {
            textMode = group.indexOfChild(group.findViewById(id));
            preview.invalidate();
        });
        content.addView(texts, row(4));

        Switch moving = new Switch(this);
        moving.setText("Animated bubble");
        moving.setTextColor(TEXT);
        moving.setChecked(animate);
        moving.setOnCheckedChangeListener((button, on) -> {
            animate = on;
            preview.invalidate();
        });
        content.addView(moving, row(20));
        content.addView(label("Only people who also use HushMessenger see it move.", 12, MUTED, false), row(4));

        Button reset = new Button(this);
        reset.setText("Reset to default");
        reset.setOnClickListener(clicked -> {
            colors = NoteBubbleStyle.DEFAULT_COLORS.clone();
            selected = 0;
            direction = NoteBubbleStyle.DEFAULT_DIRECTION;
            textMode = 0;
            animate = false;
            SharedPreferences current = Settings.preferences;
            if (current != null) {
                current.edit().remove(NoteBubble.COLORS).remove(NoteBubble.DIRECTION).remove(NoteBubble.TEXT)
                    .remove(NoteBubble.ANIMATE).apply();
            }
            recreate();
        });
        content.addView(reset, row(24));
        return page;
    }

    private RadioButton radio(String text, int index) {
        RadioButton choice = new RadioButton(this);
        choice.setId(View.generateViewId());
        choice.setText(text);
        choice.setTextColor(TEXT);
        return choice;
    }

    private GradientDrawable disc(int color, int stroke) {
        GradientDrawable shape = new GradientDrawable();
        shape.setShape(GradientDrawable.OVAL);
        shape.setColor(color);
        if (stroke != 0) shape.setStroke(dp(3), stroke);
        return shape;
    }

    private void addColor() {
        if (colors.length >= NoteBubbleStyle.MAX_COLORS) return;
        int[] grown = new int[colors.length + 1];
        System.arraycopy(colors, 0, grown, 0, colors.length);
        grown[colors.length] = colors[colors.length - 1];
        colors = grown;
        selected = colors.length - 1;
        refresh();
    }

    private void removeColor() {
        if (colors.length <= NoteBubbleStyle.MIN_COLORS) return;
        int[] shrunk = new int[colors.length - 1];
        System.arraycopy(colors, 0, shrunk, 0, shrunk.length);
        colors = shrunk;
        if (selected >= colors.length) selected = colors.length - 1;
        refresh();
    }

    private void refresh() {
        refreshSwatches();
        if (selected < colors.length) {
            fillingHex = true;
            hex.setText(NoteBubbleStyle.formatColor(colors[selected]));
            fillingHex = false;
        }
        preview.invalidate();
    }

    private void refreshSwatches() {
        for (int i = 0; i < swatches.length; i++) {
            boolean shown = i < colors.length;
            swatches[i].setVisibility(shown ? View.VISIBLE : View.GONE);
            if (shown) swatches[i].setBackground(disc(colors[i], i == selected ? 0xFFFFFFFF : 0xFF3A3D42));
        }
    }

    private String textValue() {
        return textMode == 1 ? "FFFFFF" : textMode == 2 ? "000000" : "";
    }

    private void save() {
        SharedPreferences prefs = Settings.preferences;
        if (prefs == null) {
            Toast.makeText(this, "Can't save right now", Toast.LENGTH_SHORT).show();
            return;
        }
        prefs.edit().putString(NoteBubble.COLORS, NoteBubbleStyle.formatColors(colors))
            .putString(NoteBubble.DIRECTION, String.valueOf(direction))
            .putString(NoteBubble.TEXT, textValue())
            .putBoolean(NoteBubble.ANIMATE, animate)
            .putBoolean(NoteBubble.KEY, useSwitch == null || useSwitch.isChecked()).apply();
        Toast.makeText(this, "Bubble saved. Your next note uses it.", Toast.LENGTH_SHORT).show();
        finish();
    }

    /** The bubble as it will look, drawn with the same rules the sender and the viewer use. */
    private final class PreviewView extends View {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dots = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint words = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Matrix matrix = new Matrix();

        PreviewView(Context context) {
            super(context);
            words.setTextAlign(Paint.Align.CENTER);
            words.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 18, getResources().getDisplayMetrics()));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            float bubbleW = Math.min(w, dp(260)), bubbleH = h * 0.5f;
            float left = (w - bubbleW) / 2f, top = h * 0.08f;
            float[] line = NoteBubbleStyle.line(direction);
            float x0 = left + line[0] * bubbleW, y0 = top + line[1] * bubbleH;
            float x1 = left + line[2] * bubbleW, y1 = top + line[3] * bubbleH;
            LinearGradient shader = new LinearGradient(x0, y0, x1, y1, colors, null,
                animate ? Shader.TileMode.MIRROR : Shader.TileMode.CLAMP);
            if (animate) {
                float dx = x1 - x0, dy = y1 - y0;
                float length = (float) Math.sqrt(dx * dx + dy * dy);
                float shift = NoteBubbleStyle.offset(System.currentTimeMillis(), NoteBubbleStyle.PERIOD_MS, length);
                matrix.setTranslate(dx / length * shift, dy / length * shift);
                shader.setLocalMatrix(matrix);
            }
            fill.setShader(shader);
            float radius = dp(26);
            canvas.drawRoundRect(new RectF(left, top, left + bubbleW, top + bubbleH), radius, radius, fill);
            dots.setColor(colors[0]);
            float centerX = w / 2f;
            canvas.drawCircle(centerX - dp(38), top + bubbleH + dp(10), dp(9), dots);
            canvas.drawCircle(centerX - dp(52), top + bubbleH + dp(26), dp(5), dots);
            words.setColor(NoteBubbleStyle.textColor(textValue(), colors, false));
            canvas.drawText("Your note", w / 2f, top + bubbleH / 2f + words.getTextSize() / 3f, words);
            if (animate) postInvalidateOnAnimation();
        }
    }
}
