package com.example.dpadplayer.dpad

import android.view.KeyEvent
import android.view.View

/**
 * Left/Right switch tabs: acts on the first key-down only (no auto-repeat racing
 * through tabs), wraps at both ends, and leaves the keys to a focused text field
 * whose cursor can still move.
 */
object TabKeys {

    /**
     * @return true when the event was used (or swallowed as a repeat) for tab switching.
     */
    fun handle(
        event: KeyEvent,
        focused: View?,
        current: Int,
        count: Int,
        select: (Int) -> Unit
    ): Boolean {
        val keyCode = event.keyCode
        if (keyCode != KeyEvent.KEYCODE_DPAD_LEFT && keyCode != KeyEvent.KEYCODE_DPAD_RIGHT) return false
        if (count <= 1) return false
        if (DpadKeys.cursorOwns(focused, keyCode)) return false
        if (event.action != KeyEvent.ACTION_DOWN) return false
        if (event.repeatCount > 0) return true
        val step = if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1
        select(((current + step) % count + count) % count)
        return true
    }
}
