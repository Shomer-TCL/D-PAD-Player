package com.example.dpadplayer.dpad

import android.view.KeyEvent

/**
 * Splits the OK key into a click (short press, fired on key-up) and a hold
 * (fired once, on the first auto-repeat of the key-down).
 *
 * One tracker per view. Feed it every OK key event the view receives; it consumes them all.
 * A key-up without a matching key-down (e.g. focus arrived while OK was already held on
 * another view) is swallowed, so a screen change never triggers a second, stray click.
 */
class OkHoldTracker {

    private var press: Triple<Int, Int, Long>? = null
    private var okHeld = false
    private var holdHandled = false

    fun reset() {
        press = null
        okHeld = false
        holdHandled = false
    }

    /**
     * @param onClick runs on key-up after a short press.
     * @param onHold runs once when the key starts repeating; return true if it did something.
     *               If it returns false, the release still counts as a click.
     */
    fun onOkKey(event: KeyEvent, onClick: () -> Unit, onHold: (() -> Boolean)?): Boolean {
        val key = Triple(event.deviceId, event.keyCode, event.downTime)
        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (event.repeatCount == 0) {
                    press = key
                    okHeld = false
                    holdHandled = false
                } else if (press == key && !okHeld) {
                    okHeld = true
                    holdHandled = onHold?.invoke() ?: false
                }
                return true
            }
            KeyEvent.ACTION_UP -> {
                if (press != key) return true
                val swallow = okHeld && holdHandled
                reset()
                if (!swallow && !event.isCanceled) onClick()
                return true
            }
            else -> return false
        }
    }
}
