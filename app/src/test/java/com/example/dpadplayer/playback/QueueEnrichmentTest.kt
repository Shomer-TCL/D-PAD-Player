package com.example.dpadplayer.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueEnrichmentTest {
    private data class Item(val id: Int, val text: String = "")

    @Test fun aMovedItemGetsItsOwnMetadataWithoutReplacingTheOldIndex() {
        val source = Item(1)
        val other = Item(2)
        val queue = mutableListOf(other, source)
        val result = Item(1, "metadata")
        assertTrue(replaceOwnedQueueEntries(queue, source, result))
        assertSame(other, queue[0])
        assertSame(result, queue[1])
        assertEquals(listOf(2, 1), queue.map { it.id })
    }

    @Test fun aRemovedOrAlreadyReplacedItemDoesNotAcceptTheOlderResult() {
        val source = Item(1)
        val replacement = Item(1)
        val current = Item(2)
        val queue = mutableListOf(replacement, current)
        assertFalse(replaceOwnedQueueEntries(queue, source, Item(1, "old result")))
        assertSame(replacement, queue[0])
        assertSame(current, queue[1])
    }

    @Test fun identicalSourceInstancesKeepTheirDuplicatePositionsAndReceiveTheSameDisplayUpdate() {
        val source = Item(1)
        val other = Item(2)
        val result = Item(1, "metadata")
        val queue = mutableListOf(source, other, source)
        assertTrue(replaceOwnedQueueEntries(queue, source, result))
        assertEquals(listOf(1, 2, 1), queue.map { it.id })
        assertSame(result, queue[0])
        assertSame(other, queue[1])
        assertSame(result, queue[2])
    }
}
