package com.example.dpadplayer

import android.content.Context
import android.view.View
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.dpadplayer.dpad.RowStepper

class FocusLinearLayoutManager(context: Context) : LinearLayoutManager(context) {

    /** Called whenever a child at [position] receives focus. Use to track last-focused position. */
    var onFocusPosition: ((position: Int) -> Unit)? = null

    override fun onRequestChildFocus(
        parent: RecyclerView,
        state: RecyclerView.State,
        child: View,
        focused: View?
    ): Boolean {
        val position = getPosition(child)
        if (position != RecyclerView.NO_POSITION) {
            if (child.top < parent.paddingTop || child.bottom > parent.height - parent.paddingBottom) {
                scrollToPosition(position)
            }
            onFocusPosition?.invoke(position)
        }
        return true
    }

    override fun onInterceptFocusSearch(focused: View, direction: Int): View? {
        if (direction != View.FOCUS_DOWN && direction != View.FOCUS_UP) return null

        val rv = findOwnerRecyclerView(focused) ?: run {
            return null
        }

        var itemView: View = focused
        while (itemView.parent !== rv) {
            itemView = (itemView.parent as? View) ?: return null
        }

        val currentPos = rv.getChildAdapterPosition(itemView)
        if (currentPos == RecyclerView.NO_POSITION) {
            return null
        }

        val nextPos = when (direction) {
            View.FOCUS_DOWN -> currentPos + 1
            View.FOCUS_UP   -> currentPos - 1
            else -> return null
        }

        val itemCount = rv.adapter?.itemCount ?: return null
        if (nextPos < 0 || nextPos >= itemCount) {
            // Allow default focus search to take over when we hit list bounds
            return null
        }

        val nextView = findViewByPosition(nextPos) ?: run {
            // Next row not laid out yet: scroll it in and focus it after layout, so one
            // press still moves exactly one row instead of letting the platform jump.
            return if (RowStepper.focusRow(rv, nextPos, R.id.clickable_item)) focused else null
        }
        val target = nextView.findViewById<View?>(R.id.clickable_item) ?: nextView
        return target
    }

    private fun findOwnerRecyclerView(view: View): RecyclerView? {
        var v: View? = view
        while (v != null) {
            if (v is RecyclerView && v.layoutManager === this) return v
            v = v.parent as? View
        }
        return null
    }

}
