package com.example.dpadplayer.dpad

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HorizontalEditTest {
    @Test fun selectionCanCollapseAtEitherTextEdgeInEitherSelectionOrder() {
        for ((start, end) in listOf(0 to 3, 3 to 0, 1 to 4, 4 to 1, 0 to 4, 4 to 0)) {
            assertTrue(ownsHorizontalEdit(4, start, end, left = true))
            assertTrue(ownsHorizontalEdit(4, start, end, left = false))
        }
    }

    @Test fun aCollapsedCursorAndAnEmptyFieldRetainTheirTabBoundaries() {
        assertFalse(ownsHorizontalEdit(4, 0, 0, left = true))
        assertTrue(ownsHorizontalEdit(4, 0, 0, left = false))
        assertTrue(ownsHorizontalEdit(4, 4, 4, left = true))
        assertFalse(ownsHorizontalEdit(4, 4, 4, left = false))
        assertFalse(ownsHorizontalEdit(0, 0, 0, left = false))
        assertFalse(ownsHorizontalEdit(4, -1, -1, left = false))
    }
}
