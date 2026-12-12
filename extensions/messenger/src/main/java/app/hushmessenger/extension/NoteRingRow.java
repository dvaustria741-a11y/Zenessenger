package app.hushmessenger.extension;

import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;

/**
 * The colors under Note avatar ring: two to four "RRGGBB" values, comma separated. Empty means the bubble's colors are
 * used. Save checks them before storing, and says what the last post did with the ring.
 */
final class NoteRingRow {
    private final SettingsActivity page;
    private EditText colors;
    private android.widget.TextView last;

    NoteRingRow(SettingsActivity page) {
        this.page = page;
    }

    void addTo(LinearLayout content) {
        String saved = Settings.preferences == null ? "" : Settings.preferences.getString(NoteRing.COLORS, "");
        colors = page.ui.field(page.text.get("note_ring_hint"), 40, true);
        colors.setTag("note_ring_colors");
        colors.setText(saved);
        page.ui.add(content, page.ui.text(page.text.get("note_ring_colors"), 14, page.ui.text, true), 8);
        page.ui.add(content, colors, 8);
        Button save = page.ui.button(page.text.get("note_ring_save"));
        save.setOnClickListener(clicked -> save());
        page.ui.add(content, save, 8);
        last = page.ui.text("", 13, page.ui.muted, false);
        page.ui.add(content, last, 8);
        showLast();
    }

    private void showLast() {
        String text = Settings.preferences == null ? null : Settings.preferences.getString(NoteRing.LAST_POST, null);
        last.setText(text == null ? "" : page.text.get("note_ring_last", text));
    }

    private void save() {
        String typed = colors.getText().toString().trim();
        if (!typed.isEmpty()) {
            int[] parsed = NoteBubbleStyle.parseColors(typed.replace(" ", ""));
            if (parsed == null) {
                page.feedback(page.text.get("note_ring_invalid"), Toast.LENGTH_SHORT);
                return;
            }
            typed = NoteBubbleStyle.formatColors(parsed);
            colors.setText(typed);
        }
        if (Settings.preferences != null) Settings.preferences.edit().putString(NoteRing.COLORS, typed).apply();
        page.feedback(page.text.get("note_ring_saved"), Toast.LENGTH_SHORT);
    }
}
