package com.example.dpadplayer.playback

/**
 * An asynchronous enrichment only owns the unchanged queue objects it started from.
 * Their positions can change; a newer replacement or removed entry does not belong to it.
 * Every occurrence of the same source object refers to the same media metadata.
 */
internal fun <T : Any> replaceOwnedQueueEntries(queue: MutableList<T>, source: T, enriched: T): Boolean {
    if (source == enriched) return false
    var changed = false
    for (index in queue.indices) {
        if (queue[index] === source) {
            queue[index] = enriched
            changed = true
        }
    }
    return changed
}
