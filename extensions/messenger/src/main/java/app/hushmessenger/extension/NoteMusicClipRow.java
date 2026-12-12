package app.hushmessenger.extension;

import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.List;

/**
 * The lengths under Note music clip length: 30 seconds, 60, 90 and Full song. Until one is picked 30 seconds is
 * checked, since that's Messenger's own. A pick saves the moment it's tapped, and a note's song takes it the next time
 * the music editor or a note's song opens.
 */
final class NoteMusicClipRow {
    private final SettingsActivity page;
    private final List<RadioButton> choices = new ArrayList<>();

    NoteMusicClipRow(SettingsActivity page) {
        this.page = page;
    }

    void addTo(LinearLayout content) {
        RadioGroup group = new RadioGroup(page);
        group.setTag("note_music_clip_choices");
        group.setOrientation(LinearLayout.VERTICAL);
        for (String choice : NoteMusicClip.CHOICES) {
            RadioButton button = page.radio(NoteMusicClip.LEVEL + "_" + choice, label(choice));
            button.setOnClickListener(clicked -> pick(choice));
            group.addView(button, new RadioGroup.LayoutParams(-1, -2));
            choices.add(button);
        }
        page.ui.add(content, group, 4);
        page.ui.add(content, page.ui.text(page.text.get("note_music_clip_help"), 13, page.ui.muted, false), 8);
        fill();
    }

    String label(String choice) {
        if (NoteMusicClip.FULL.equals(choice)) return page.text.get("note_music_clip_full");
        return page.text.get("note_music_clip_seconds", choice);
    }

    void fill() {
        String checked = NoteMusicClip.LEVEL + "_" + NoteMusicClip.picked();
        for (RadioButton choice : choices) choice.setChecked(choice.getTag().equals(checked));
    }

    private void pick(String choice) {
        if (Settings.preferences != null) Settings.preferences.edit().putString(NoteMusicClip.LEVEL, choice).apply();
        fill();
        page.feedback(page.text.get("note_music_clip_picked", label(choice)), Toast.LENGTH_SHORT);
    }
}
