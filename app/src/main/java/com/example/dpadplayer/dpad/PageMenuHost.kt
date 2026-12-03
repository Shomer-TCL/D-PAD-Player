package com.example.dpadplayer.dpad

/**
 * A screen with a page-level menu that the left soft key (or Menu) can open
 * when the focused row has no menu of its own.
 */
interface PageMenuHost {
    /** Opens the page menu. Returns false when there is nothing to show. */
    fun showPageMenu(): Boolean
}
