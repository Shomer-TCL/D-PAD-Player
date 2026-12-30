package com.example.dpadplayer
import android.view.KeyEvent
import org.junit.Assert.*
import org.junit.Test

class NativeMusicUiTest {
    @Test fun keypadCommandsAreIndependentOfFocus() {
        for (key in listOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER))
            assertEquals("TOGGLE", NativeMusicKeys.playerCommand(key))
        assertNull(NativeMusicKeys.playerCommand(KeyEvent.KEYCODE_DPAD_LEFT))
        assertNull(NativeMusicKeys.playerCommand(KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals("PREV", NativeMusicKeys.arrowTap(KeyEvent.KEYCODE_DPAD_LEFT))
        assertEquals("NEXT", NativeMusicKeys.arrowTap(KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals("SEEK_BWD", NativeMusicKeys.arrowHold(KeyEvent.KEYCODE_DPAD_LEFT))
        assertEquals("SEEK_FWD", NativeMusicKeys.arrowHold(KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals("VOLUME_UP", NativeMusicKeys.playerCommand(KeyEvent.KEYCODE_DPAD_UP))
        assertEquals("VOLUME_DOWN", NativeMusicKeys.playerCommand(KeyEvent.KEYCODE_DPAD_DOWN))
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

    @Test fun arrowsDistinguishShortHoldAndCancelledRelease() {
        val policy = NativeArrowHold(500, 450, 3)
        val left = NativeArrowHold.Identity(KeyEvent.KEYCODE_DPAD_LEFT, 4, 1000)
        val right = NativeArrowHold.Identity(KeyEvent.KEYCODE_DPAD_RIGHT, 4, 2000)
        policy.begin(left)
        assertNull(policy.hold(left, 1300))
        assertEquals("PREV", policy.release(left, 1400, false))
        assertNull(policy.release(left, 1500, false))

        policy.begin(right)
        assertNull(policy.hold(right.copy(device = 5), 2500))
        assertEquals("SEEK_FWD", policy.hold(right, 2500))
        assertNull(policy.hold(right, 2600, force = true))
        assertEquals("SEEK_FWD", policy.hold(right, 2950))
        assertEquals("SEEK_FWD", policy.hold(right, 3400))
        assertNull(policy.hold(right, 3850)) // bounded held repeat
        assertNull(policy.release(right, 3900, false)) // no extra skip on key-up

        policy.begin(left)
        assertEquals("SEEK_BWD", policy.release(left, 1600, false)) // no-repeat driver
        policy.begin(left)
        assertNull(policy.release(left, 1300, true))
        policy.begin(right)
        policy.reset() // window loss, another key or screen replacement
        assertNull(policy.hold(right, 3000, force = true))
        assertNull(policy.release(right, 3100, false))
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
