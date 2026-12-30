package com.example.dpadplayer
import android.view.KeyEvent
import org.junit.Assert.*
import org.junit.Test

class NativeMusicUiTest {
    @Test fun keypadCommandsAreIndependentOfFocus() {
        for (key in listOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER))
            assertEquals("TOGGLE", NativeMusicKeys.playerCommand(key))
        assertEquals("PREV", NativeMusicKeys.playerCommand(KeyEvent.KEYCODE_DPAD_LEFT))
        assertEquals("NEXT", NativeMusicKeys.playerCommand(KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals("SEEK_BWD", NativeMusicKeys.playerCommand(KeyEvent.KEYCODE_DPAD_UP))
        assertEquals("SEEK_FWD", NativeMusicKeys.playerCommand(KeyEvent.KEYCODE_DPAD_DOWN))
        assertNull(NativeMusicKeys.playerCommand(KeyEvent.KEYCODE_BACK))
        assertNull(NativeMusicKeys.playerCommand(KeyEvent.KEYCODE_SOFT_LEFT))
        assertNull(NativeMusicKeys.playerCommand(KeyEvent.KEYCODE_1))
    }

    @Test fun physicalMediaKeyMappingIsIndependentFromPlayerFocus() {
        assertEquals("TOGGLE", NativeMusicKeys.mediaCommand(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
        assertEquals("NEXT", NativeMusicKeys.mediaCommand(KeyEvent.KEYCODE_MEDIA_NEXT))
        assertEquals("PREV", NativeMusicKeys.mediaCommand(KeyEvent.KEYCODE_MEDIA_PREVIOUS))
        assertNull(NativeMusicKeys.mediaCommand(KeyEvent.KEYCODE_DPAD_CENTER))
        assertNull(NativeMusicKeys.mediaCommand(KeyEvent.KEYCODE_DPAD_LEFT))
    }

    @Test fun twentyThousandSourcesAndDuplicateAmbiguity() {
        val keys = (0 until 20000).map { "synthetic:$it" }
        val index = UniqueSourceIndex(keys)
        for (n in 0 until 20000 step 7) assertEquals(n, index.position(keys[n]))
        assertEquals(-1, index.position(null))
        assertEquals(-1, index.position("not present"))
        val duplicated = UniqueSourceIndex(keys + keys[123])
        assertEquals(-1, duplicated.position(keys[123]))
        assertEquals(19999, duplicated.position(keys.last()))
    }

    @Test fun positionFormattingIsBoundedAndStable() {
        assertEquals("0:00", formatMusicTime(-1))
        assertEquals("0:09", formatMusicTime(9999))
        assertEquals("60:01", formatMusicTime(3601000))
        assertEquals("150:00", formatMusicTime(9000000))
    }
}
