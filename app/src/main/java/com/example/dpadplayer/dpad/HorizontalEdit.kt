package com.example.dpadplayer.dpad

/** A nonempty selection owns either arrow so the editor can collapse it at either edge. */
internal fun ownsHorizontalEdit(length: Int, start: Int, end: Int, left: Boolean): Boolean {
    if (length <= 0 || start !in 0..length || end !in 0..length) return false
    if (start != end) return true
    return if (left) start > 0 else start < length
}
