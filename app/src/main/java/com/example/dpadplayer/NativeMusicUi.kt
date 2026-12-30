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
        KeyEvent.KEYCODE_DPAD_LEFT -> "PREV"
        KeyEvent.KEYCODE_DPAD_RIGHT -> "NEXT"
        KeyEvent.KEYCODE_DPAD_UP -> "SEEK_BWD"
        KeyEvent.KEYCODE_DPAD_DOWN -> "SEEK_FWD"
        else -> if (DpadKeys.isOk(code)) "TOGGLE" else null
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
