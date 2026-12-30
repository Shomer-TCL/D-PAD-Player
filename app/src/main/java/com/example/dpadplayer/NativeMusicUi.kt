package com.example.dpadplayer

import android.view.KeyEvent
import com.example.dpadplayer.dpad.DpadKeys

/** Deterministic keypad transport mapping, independent of focused view or theme. */
internal object NativeMusicKeys {
    fun mediaCommand(code: Int): String? = when (code) {
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> "TOGGLE"
        KeyEvent.KEYCODE_MEDIA_NEXT -> "NEXT"
        KeyEvent.KEYCODE_MEDIA_PREVIOUS -> "PREV"
        else -> null
    }

    fun playerCommand(code: Int): String? = when (code) {
        KeyEvent.KEYCODE_DPAD_UP -> "VOLUME_UP"
        KeyEvent.KEYCODE_DPAD_DOWN -> "VOLUME_DOWN"
        else -> if (DpadKeys.isOk(code)) "TOGGLE" else null
    }

    fun isHorizontalArrow(code: Int) =
        code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT

    fun arrowTap(code: Int): String? = when (code) {
        KeyEvent.KEYCODE_DPAD_LEFT -> "PREV"
        KeyEvent.KEYCODE_DPAD_RIGHT -> "NEXT"
        else -> null
    }

    fun arrowHold(code: Int): String? = when (code) {
        KeyEvent.KEYCODE_DPAD_LEFT -> "SEEK_BWD"
        KeyEvent.KEYCODE_DPAD_RIGHT -> "SEEK_FWD"
        else -> null
    }
}

/** Avoid locale formatter allocation on frequent position ticks; match the old minutes:seconds display. */
internal fun formatMusicTime(ms: Long): String {
    val seconds = ms.coerceAtLeast(0L) / 1000L
    val tail = seconds % 60L
    return "${seconds / 60L}:${if (tail < 10) "0" else ""}$tail"
}

/** One build per list revision. Duplicate sources return no unambiguous row. */
internal class UniqueSourceIndex<K>(keys: List<K>) {
    private val positions = HashMap<K, Int>(keys.size)
    init {
        keys.forEachIndexed { index, key ->
            positions[key] = if (positions.containsKey(key)) -1 else index
        }
    }
    fun position(key: K?): Int = if (key == null) -1 else positions[key] ?: -1
}


/**
 * Pure timing and identity policy for one physical horizontal press.
 * A hold fires at threshold (timer/synthetic long-press/repeat), subsequent held
 * repeats are bounded and rate-limited; release never also skips the track.
 */
internal class NativeArrowHold(
    private val thresholdMs: Long,
    private val repeatIntervalMs: Long = 450L,
    private val maxSteps: Int = 12
) {
    data class Identity(val code: Int, val device: Int, val downTime: Long)
    private var press: Identity? = null
    private var steps = 0
    private var lastSeek = Long.MIN_VALUE

    fun begin(identity: Identity) {
        reset()
        if (NativeMusicKeys.isHorizontalArrow(identity.code)) press = identity
    }

    fun hold(identity: Identity, eventTime: Long, force: Boolean = false): String? {
        if (press != identity || steps >= maxSteps) return null
        if (steps == 0 && !force && eventTime - identity.downTime < thresholdMs) return null
        if (steps > 0 && eventTime - lastSeek < repeatIntervalMs) return null
        steps++
        lastSeek = eventTime
        return NativeMusicKeys.arrowHold(identity.code)
    }

    fun release(identity: Identity, eventTime: Long, cancelled: Boolean): String? {
        if (press != identity) return null
        val command = when {
            cancelled || steps > 0 -> null
            eventTime - identity.downTime >= thresholdMs -> NativeMusicKeys.arrowHold(identity.code)
            else -> NativeMusicKeys.arrowTap(identity.code)
        }
        reset()
        return command
    }

    fun reset() {
        press = null
        steps = 0
        lastSeek = Long.MIN_VALUE
    }
}
