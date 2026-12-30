package com.example.dpadplayer

import android.util.Log
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.PopupMenu
import android.widget.TextView
import com.bumptech.glide.Glide
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.example.dpadplayer.playback.Track

class TrackAdapter(
    private var items: List<Track>,
    private val isQueue: Boolean = false,
    private val onTrackClick: (Int) -> Unit,
    private val onTrackLongClick: ((Int) -> Boolean)? = null,
    /** Optional: override the popup menu items. If null, default (Add to playlist) is used. */
    private val onMenuClick: ((anchor: View, track: Track, index: Int) -> Unit)? = null
) : RecyclerView.Adapter<TrackAdapter.VH>() {

    private var selectedIndex = -1
    private var itemKeys: List<Any> = items.map { it.uri }
    private var sourceIndex = UniqueSourceIndex(items.map { it.uri })
    private val selectionPayload = Any()
    private fun rebuildSourceIndex() { sourceIndex = UniqueSourceIndex(items.map { it.uri }) }

    /** Called from outside to bind a popup-menu handler. */
    var menuClickListener: ((anchor: View, track: Track, index: Int) -> Unit)? = onMenuClick

    fun updateTracks(newItems: List<Track>, stableKeys: List<Any> = newItems.map { it.uri }) {
        require(stableKeys.size == newItems.size)
        if (items === newItems && itemKeys == stableKeys) return
        if (isQueue) {
            // Keep holders/focus for metadata-only refreshes, including repeated tracks in a queue.
            // Reorders already notifyItemMoved via moveItem; replacements with changed identities still
            // require rebinding the queue without guessing which occurrence of a duplicate is which.
            if (itemKeys == stableKeys) {
                val oldItems = items
                items = newItems.toList()
                rebuildSourceIndex()
                items.indices.forEach { index ->
                    if (oldItems[index] !== items[index]) notifyItemChanged(index)
                }
                return
            }
            items = newItems.toList()
            itemKeys = stableKeys.toList()
            rebuildSourceIndex()
            notifyDataSetChanged()
            return
        }
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = items.size
            override fun getNewListSize() = newItems.size
            override fun areItemsTheSame(o: Int, n: Int) = itemKeys[o] == stableKeys[n]
            override fun areContentsTheSame(o: Int, n: Int) = items[o] == newItems[n]
        })
        items = newItems
        itemKeys = stableKeys.toList()
        rebuildSourceIndex()
        diff.dispatchUpdatesTo(this)
    }

    /** Map the active source to this adapter, never to a position in a different queue. */
    fun indexForSource(uri: android.net.Uri?): Int = sourceIndex.position(uri)

    fun setSelectedSource(uri: android.net.Uri?) = setSelectedIndex(indexForSource(uri))

    fun setSelectedIndex(index: Int) {
        val old = selectedIndex
        if (old == index) return
        selectedIndex = index
        if (old in items.indices) notifyItemChanged(old, selectionPayload)
        if (index in items.indices) notifyItemChanged(index, selectionPayload)
    }

    fun itemAt(index: Int): Track? = items.getOrNull(index)

    fun moveItem(from: Int, to: Int): Boolean {
        if (!isQueue) return false
        if (from !in items.indices || to !in items.indices || from == to) return false
        val mutable = items.toMutableList()
        val moved = mutable.removeAt(from)
        mutable.add(to, moved)
        items = mutable
        itemKeys = itemKeys.toMutableList().apply { add(to, removeAt(from)) }
        rebuildSourceIndex()
        notifyItemMoved(from, to)
        return true
    }

    inner class VH(view: View) : RecyclerView.ViewHolder(view) {
        val art: ImageView     = view.findViewById(R.id.tv_item_art)
        val title: TextView    = view.findViewById(R.id.tv_item_title)
        val artist: TextView   = view.findViewById(R.id.tv_item_artist)
        val menuBtn: ImageView = view.findViewById(R.id.btn_track_menu)
        val indicator: View    = view.findViewById(R.id.playing_indicator)

        private val clickable: View = view.findViewById(R.id.clickable_item)
        var boundKey: Any? = null

        private fun livePosition(): Int {
            val position = bindingAdapterPosition
            return if (boundKey != null && itemKeys.getOrNull(position) == boundKey) position
                else RecyclerView.NO_POSITION
        }

        init {
            // Use anrimian-style clickable overlay: background/ripple + focus are applied to clickable_item
            applyItemFocusBackground(clickable)
            clickable.setOnClickListener {
                try {
                    val pos = livePosition()
                    if (pos == RecyclerView.NO_POSITION) return@setOnClickListener
                    onTrackClick(pos)
                } catch (e: Exception) {
                    // Log the exception so we can capture a stack trace in logcat when reproducing the crash.
                    Log.e("TrackAdapter", "onTrackClick failed for position=$bindingAdapterPosition", e)
                }
            }
            clickable.setOnLongClickListener {
                try {
                    val pos = livePosition()
                    if (pos == RecyclerView.NO_POSITION) return@setOnLongClickListener false
                    // No custom long-click: a touch long press opens the row's menu,
                    // except in the queue, where long press starts drag-to-reorder.
                    onTrackLongClick?.invoke(pos) ?: if (isQueue) false else menuBtn.performClick()
                } catch (e: Exception) {
                    Log.e("TrackAdapter", "onTrackLongClick failed for position=$bindingAdapterPosition", e)
                    false
                }
            }
            // Holding OK opens the same menu as the row's ⋮ button.
            clickable.setupDpadItem(onHold = { menuBtn.performClick() }) {
                try {
                    val pos = livePosition()
                    if (pos == RecyclerView.NO_POSITION) return@setupDpadItem
                    onTrackClick(pos)
                } catch (e: Exception) {
                    Log.e("TrackAdapter", "setupDpadItem onTrackClick failed for position=$bindingAdapterPosition", e)
                }
            }
            menuBtn.setOnClickListener { v ->
                try {
                    val pos = livePosition()
                    if (pos == RecyclerView.NO_POSITION) return@setOnClickListener
                    val track = items[pos]
                    val listener = menuClickListener
                    if (listener != null) listener(v, track, pos)
                    else showDefaultMenu(v, track)
                } catch (e: Exception) {
                    Log.e("TrackAdapter", "menuBtn click failed", e)
                }
            }
            applyItemFocusBackground(menuBtn)
            menuBtn.setupDpadItem { menuBtn.performClick() }
        }

        private fun showDefaultMenu(anchor: View, track: Track) {
            val ctx = anchor.context
            if (ctx is MainActivity) {
                ctx.showTrackMenu(anchor, track)
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_track, parent, false)
        return VH(v)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val track = items[position]
        holder.boundKey = itemKeys[position]
        holder.title.text  = track.title
        // Show "Artist · 3:45" in secondary line
        holder.artist.text = holder.itemView.context.getString(
            R.string.track_subtitle, track.artist, formatMs(track.duration)
        )
        // Decorative thumbnail — the row already reads out title + artist.
        holder.art.contentDescription = null

        // Load album art thumbnail; fall back to music note placeholder
        Glide.with(holder.itemView)
            .load(track.albumArtUri).override(64, 64)
            .placeholder(R.drawable.ic_music_note)
            .error(R.drawable.ic_music_note)
            .fallback(R.drawable.ic_music_note)
            .into(holder.art)

        holder.itemView.findViewById<View?>(R.id.clickable_item)?.announceRow(track.title, holder.artist.text)
        bindSelection(holder, position)
    }

    override fun onBindViewHolder(holder: VH, position: Int, payloads: MutableList<Any>) {
        if (payloads.isNotEmpty() && payloads.all { it === selectionPayload }) bindSelection(holder, position)
        else super.onBindViewHolder(holder, position, payloads)
    }

    private fun bindSelection(holder: VH, position: Int) {
        val isActive = position == selectedIndex
        // Activate only the clickable_item overlay (not the whole row or menuBtn)
        // so the "now playing" highlight covers exactly what the focus highlight covers.
        val clickableItem = holder.itemView.findViewById<View?>(R.id.clickable_item)
        if (clickableItem != null) {
            clickableItem.isActivated = isActive
        } else {
            holder.itemView.isActivated = isActive
        }
        holder.indicator.visibility = if (isActive) View.VISIBLE else View.INVISIBLE

        if (isActive) {
            clickableItem?.stateDescription = holder.itemView.context.getString(R.string.cd_now_playing_indicator)
        } else {
            clickableItem?.stateDescription = null
        }
    }

    override fun getItemCount() = items.size

    private fun formatMs(ms: Long): String = formatMusicTime(ms)
}
