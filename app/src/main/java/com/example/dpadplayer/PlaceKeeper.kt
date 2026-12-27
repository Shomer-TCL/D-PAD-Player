package com.example.dpadplayer

import android.app.Activity
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * Keeps the focused row or button when the screen is rebuilt for a light/dark change. The screens
 * themselves focus their first row when opened; this puts the focus back once their rows are there.
 */
object PlaceKeeper {
    private const val LIST = "look_list"
    private const val ROW = "look_row"
    private const val TOP = "look_top"
    private const val VIEW = "look_view"

    fun save(activity: Activity, out: Bundle) {
        val focused = activity.currentFocus ?: return
        out.putInt(VIEW, focused.id)
        var child: View = focused
        while (true) {
            val parent = child.parent as? View ?: return
            // ViewPager2 is a RecyclerView inside too: only a list with an id of its own counts.
            if (parent is RecyclerView && parent.id != View.NO_ID && parent.layoutManager is LinearLayoutManager) {
                out.putInt(LIST, parent.id)
                out.putInt(ROW, parent.getChildAdapterPosition(child))
                out.putInt(TOP, child.top - parent.paddingTop)
                return
            }
            child = parent
        }
    }

    fun restore(activity: Activity, saved: Bundle?) {
        if (saved == null || !saved.containsKey(VIEW)) return
        val root = activity.window.decorView
        val until = SystemClock.uptimeMillis() + 3000
        val touched = SystemClock.uptimeMillis()
        var held = 0
        root.post(object : Runnable {
            override fun run() {
                if (activity.isFinishing || activity.isDestroyed || SystemClock.uptimeMillis() > until) return
                // Someone is already moving on: leave the focus alone.
                if ((activity as? MainActivity)?.let { it.lastKeyAt > touched } == true) return
                // Held for a few rounds, because a screen may still ask for its first row later.
                if (put(root, saved)) held++
                if (held < 5) root.postDelayed(this, 80)
            }
        })
    }

    private fun put(root: View, saved: Bundle): Boolean {
        val id = saved.getInt(VIEW)
        if (!saved.containsKey(LIST)) {
            val view = root.findViewById<View>(id) ?: return false
            return view.isShown && (view.isFocused || view.requestFocus())
        }
        val row = saved.getInt(ROW)
        val list = find(root, saved.getInt(LIST)) ?: return false
        if (row < 0 || (list.adapter?.itemCount ?: 0) <= row) return false
        val holder = list.findViewHolderForAdapterPosition(row)
        if (holder == null) {
            (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(row, saved.getInt(TOP))
            return false
        }
        val target = (if (id != View.NO_ID) holder.itemView.findViewById<View>(id) else null) ?: holder.itemView
        if (!target.isFocused) {
            list.scrollBy(0, holder.itemView.top - list.paddingTop - saved.getInt(TOP))
            return target.requestFocus()
        }
        return true
    }

    /** The list with this id that is on the screen (the library's pages all use the same id). */
    private fun find(view: View, id: Int): RecyclerView? {
        if (view is RecyclerView && view.id == id && view.isShown && view.getGlobalVisibleRect(Rect())) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i), id)?.let { return it }
        return null
    }
}
