package app.hushmessenger.extension;

import org.junit.Test;
import static org.junit.Assert.*;

public class NoteBubbleStyleTest {
    @Test public void colorsRoundTrip() {
        int[] colors = NoteBubbleStyle.parseColors("6A11CB,2575FC,#ffffff");
        assertArrayEquals(new int[] {0xFF6A11CB, 0xFF2575FC, 0xFFFFFFFF}, colors);
        assertEquals("6A11CB,2575FC,FFFFFF", NoteBubbleStyle.formatColors(colors));
    }

    @Test public void badColorListsAreRefused() {
        assertNull(NoteBubbleStyle.parseColors(null));
        assertNull(NoteBubbleStyle.parseColors("6A11CB"));
        assertNull(NoteBubbleStyle.parseColors("6A11CB,zzzzzz"));
        assertNull(NoteBubbleStyle.parseColors("000000,111111,222222,333333,444444"));
    }

    @Test public void directionFallsBackToDefault() {
        assertEquals(3, NoteBubbleStyle.direction("3"));
        assertEquals(NoteBubbleStyle.DEFAULT_DIRECTION, NoteBubbleStyle.direction("9"));
        assertEquals(NoteBubbleStyle.DEFAULT_DIRECTION, NoteBubbleStyle.direction(null));
    }

    @Test public void animationRidesInTheTextAlpha() {
        int[] colors = {0xFF000000, 0xFF101010};
        int still = NoteBubbleStyle.textColor("", colors, false);
        int moving = NoteBubbleStyle.textColor("", colors, true);
        assertFalse(NoteBubbleStyle.isAnimated(still));
        assertTrue(NoteBubbleStyle.isAnimated(moving));
        assertEquals(still & 0xFFFFFF, moving & 0xFFFFFF);
        assertEquals(0xFFFFFFFF, still);
    }

    @Test public void automaticTextFollowsBrightness() {
        assertEquals(0xFF000000, NoteBubbleStyle.autoText(new int[] {0xFFFFFFFF, 0xFFF9D423}));
        assertEquals(0xFFFFFFFF, NoteBubbleStyle.autoText(new int[] {0xFF6A11CB, 0xFF2575FC}));
    }

    @Test public void offsetLoopsSeamlessly() {
        assertEquals(0f, NoteBubbleStyle.offset(0, 6000, 100f), 0f);
        assertEquals(50f, NoteBubbleStyle.offset(1500, 6000, 100f), 0.001f);
        assertEquals(100f, NoteBubbleStyle.offset(3000, 6000, 100f), 0.001f);
        assertEquals(0f, NoteBubbleStyle.offset(6000, 6000, 100f), 0.001f);
        assertEquals(0f, NoteBubbleStyle.offset(5, 0, 100f), 0f);
    }
}
