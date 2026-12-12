package app.hushmessenger.extension;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class NoteMusicNameTest {
    @Test public void typedNamesAreTidied() {
        assertEquals("My song", NoteMusicName.clean("  My song \n"));
        assertEquals("a b", NoteMusicName.clean("a\nb"));
        assertEquals("", NoteMusicName.clean(null));
    }

    @Test public void namesAreCutAtTheLimit() {
        String long150 = "x".repeat(150);
        assertEquals(NoteMusicName.MAX_LENGTH, NoteMusicName.clean(long150).length());
    }

    @Test public void emptyTypingKeepsTheSongsOwnName() {
        assertEquals("Real title", NoteMusicName.chosen("   ", "Real title"));
        assertEquals("Real title", NoteMusicName.chosen(null, "Real title"));
        assertEquals("Mine", NoteMusicName.chosen(" Mine ", "Real title"));
    }

    @Test public void layoutNeedsFiveNames() {
        assertArrayEquals(new String[] {"A01", "A0G", "A0C", "A0B", "F5Y"}, NoteMusicName.parseLayout("A01|A0G|A0C|A0B|F5Y"));
        assertNull(NoteMusicName.parseLayout("A01|A0G|A0C|A0B"));
        assertNull(NoteMusicName.parseLayout("A01||A0C|A0B|F5Y"));
        assertNull(NoteMusicName.parseLayout(null));
    }
}
