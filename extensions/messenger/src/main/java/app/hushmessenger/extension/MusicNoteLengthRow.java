package app.hushmessenger.extension;

import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.List;

/** The lengths under Music note length: 30 seconds, 60, 90 or the full song. Until one is picked 60 seconds is checked. */
final class MusicNoteLengthRow {
    private final SettingsActivity page;
    private final List<RadioButton> choices = new ArrayList<>();

    MusicNoteLengthRow(SettingsActivity page) {
        this.page = page;
    }

    void addTo(LinearLayout content) {
        RadioGroup group = new RadioGroup(page);
        group.setTag("music_note_length_choices");
        group.setOrientation(LinearLayout.VERTICAL);
        for (String level : MusicNoteLength.LEVELS) {
            RadioButton choice = page.radio(MusicNoteLength.LEVEL + "_" + level, label(level));
            choice.setOnClickListener(clicked -> pick(level));
            group.addView(choice, new RadioGroup.LayoutParams(-1, -2));
            choices.add(choice);
        }
        page.ui.add(content, group, 4);
        page.ui.add(content, page.ui.text(page.text.get("music_note_length_help"), 13, page.ui.muted, false), 8);
        fill();
    }

    String label(String level) {
        return page.text.get("music_note_length_" + level);
    }

    void fill() {
        String checked = MusicNoteLength.LEVEL + "_" + MusicNoteLength.picked();
        for (RadioButton choice : choices) choice.setChecked(choice.getTag().equals(checked));
    }

    private void pick(String level) {
        if (Settings.preferences != null) Settings.preferences.edit().putString(MusicNoteLength.LEVEL, level).apply();
        fill();
        page.feedback(page.text.get("music_note_length_picked", label(level)), Toast.LENGTH_SHORT);
    }
}
