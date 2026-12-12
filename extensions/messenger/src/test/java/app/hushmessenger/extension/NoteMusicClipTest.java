package app.hushmessenger.extension;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class NoteMusicClipTest {
    @Test public void unknownSavedChoiceIsMessengersOwnLength() {
        assertEquals("30", NoteMusicClip.normalize(null));
        assertEquals("30", NoteMusicClip.normalize("45"));
        assertEquals("90", NoteMusicClip.normalize("90"));
        assertEquals("full", NoteMusicClip.normalize("full"));
    }

    @Test public void windowsAreInMilliseconds() {
        assertEquals(30_000, NoteMusicClip.windowMs("30"));
        assertEquals(60_000, NoteMusicClip.windowMs("60"));
        assertEquals(90_000, NoteMusicClip.windowMs("90"));
        assertEquals(NoteMusicClip.FULL_PLAY_MS, NoteMusicClip.windowMs("full"));
        assertEquals(30_000, NoteMusicClip.windowMs("junk"));
    }

    @Test public void editorClipReplacesOnlyTheStockLength() {
        assertEquals(60_000, NoteMusicClip.clipMs(30_000, 0, "60"));
        assertEquals(45_000, NoteMusicClip.clipMs(45_000, 200_000, "90"));
        assertEquals(30_000, NoteMusicClip.clipMs(30_000, 200_000, "30"));
    }

    @Test public void aKnownShortSongLimitsTheClipAndFullSongIsTheWholeSong() {
        assertEquals(75_000, NoteMusicClip.clipMs(30_000, 75_000, "90"));
        assertEquals(215_000, NoteMusicClip.clipMs(30_000, 215_000, "full"));
        assertEquals(NoteMusicClip.FULL_PLAY_MS, NoteMusicClip.clipMs(30_000, 0, "full"));
    }

    @Test public void anImplausibleTrackLengthIsTakenAsUnknown() {
        assertEquals(90_000, NoteMusicClip.clipMs(30_000, 5, "90"));
        assertEquals(90_000, NoteMusicClip.clipMs(30_000, 99_999_999L, "90"));
    }

    @Test public void startMovesInOnlyWhenTheClipWouldRunPastTheSong() {
        assertEquals(10_000, NoteMusicClip.clampStartMs(10_000, 60_000, 200_000));
        assertEquals(140_000, NoteMusicClip.clampStartMs(170_000, 60_000, 200_000));
        assertEquals(0, NoteMusicClip.clampStartMs(40_000, 215_000, 215_000 - 5_000));
        assertEquals(170_000, NoteMusicClip.clampStartMs(170_000, 60_000, 0));
    }

    @Test public void layoutNeedsFourNames() {
        assertArrayEquals(new String[] {"A07", "A00", "A00", "A02"}, NoteMusicClip.parseLayout("A07|A00|A00|A02"));
        assertNull(NoteMusicClip.parseLayout("A07|A00|A02"));
        assertNull(NoteMusicClip.parseLayout("A07||A00|A02"));
        assertNull(NoteMusicClip.parseLayout(null));
    }

    @Test public void hooksPassOtherLengthsThroughUntouched() {
        assertEquals(12_345, NoteMusicClip.playMs(12_345));
        assertEquals(12_345L, NoteMusicClip.playMsLong(12_345L));
    }
}
