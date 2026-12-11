package app.hushmessenger.extension;

/**
 * Lyrics on music notes. Messenger's music note editor offers the lyrics picker only when the factory that builds it is
 * told it can; the patch runs that boolean through force. Whether the lyrics reach the people who see the note is up to
 * Facebook.
 */
public final class NoteLyrics {
    private NoteLyrics() {
    }

    /** Called from the patched factory with the boolean Messenger passed. Never turns lyrics off. */
    public static boolean force(boolean canSelectLyrics) {
        try {
            return canSelectLyrics || Settings.noteLyrics();
        } catch (RuntimeException | LinkageError error) {
            Settings.hookFailed("note_lyrics", "Can't read the lyrics switch", error);
            return canSelectLyrics;
        }
    }
}
