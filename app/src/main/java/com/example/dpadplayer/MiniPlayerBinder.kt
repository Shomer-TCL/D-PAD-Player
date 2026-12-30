package com.example.dpadplayer

import com.example.dpadplayer.dpad.DpadKeys
import com.example.dpadplayer.dpad.OkHoldTracker
import android.content.res.ColorStateList
import android.view.KeyEvent
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.bumptech.glide.Glide
import com.example.dpadplayer.playback.Track
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator

/**
 * Wires the shared `view_mini_player` bar to live playback state.
 *
 * Home and Library each embed the same bar, and both previously carried their
 * own copy of this wiring. Behaviour now lives in one place, including the
 * per-host `nextFocusUp` link, which differs because each screen stacks a
 * different widget above the bar.
 */
class MiniPlayerBinder(
    private val root: View,
    private val activity: MainActivity
) {

    private val art: ImageView = root.findViewById(R.id.mini_art)
    private val title: TextView = root.findViewById(R.id.mini_title)
    private val artist: TextView = root.findViewById(R.id.mini_artist)
    private val btnPlay: MaterialButton = root.findViewById(R.id.mini_btn_play)
    private val btnNext: MaterialButton = root.findViewById(R.id.mini_btn_next)
    private val progress: LinearProgressIndicator = root.findViewById(R.id.mini_progress)
    private var boundTrack: Track? = null
    private val openPlayer: View = root.findViewById(R.id.mini_open_player)

    /** id of the widget directly above the bar, for DPAD_UP. */
    private var focusUpTargetId: Int = View.NO_ID

    /**
     * Handles DPAD_UP from any control in the bar. Hosts override this because
     * "the thing above the bar" is a tab list that needs to focus a row, not
     * just the RecyclerView itself.
     */
    private var onFocusUp: (() -> Unit)? = null

    fun attach(focusUpTargetId: Int, onFocusUp: (() -> Unit)? = null): MiniPlayerBinder {
        this.focusUpTargetId = focusUpTargetId
        this.onFocusUp = onFocusUp

        title.isSelected = false

        // Art + text are one focus stop that opens the full player.
        applyMiniPlayerFocusBackground(openPlayer)
        openPlayer.setOnClickListener { activity.openPlayer() }
        // The title is always "selected" (it scrolls), so its color cannot come from a state list.
        val focusText = themeColorOrNull(root.context, R.attr.rowFocusText)
        val titleColors = title.textColors
        val artistColors = artist.textColors
        openPlayer.setupDpadItem(onFocusChanged = { _, hasFocus ->
            if (focusText != null) {
                title.setTextColor(if (hasFocus) ColorStateList.valueOf(focusText) else titleColors)
                artist.setTextColor(if (hasFocus) ColorStateList.valueOf(focusText) else artistColors)
            }
        }) { activity.openPlayer() }

        applyMiniPlayerFocusBackground(btnPlay)
        btnPlay.setOnClickListener { activity.togglePlayPause() }
        btnPlay.setupDpadItem(onFocusChanged = materialButtonFocusChangeHandler(btnPlay)) {
            activity.togglePlayPause()
        }

        applyMiniPlayerFocusBackground(btnNext)
        btnNext.setOnClickListener { activity.sendCmd("NEXT") }
        btnNext.setupDpadItem(onFocusChanged = materialButtonFocusChangeHandler(btnNext)) {
            activity.sendCmd("NEXT")
        }
        btnNext.contentDescription = root.context.getString(R.string.cd_next_track)

        // DPAD_UP leaves the bar for the content above it; OK clicks on key-up
        // (this listener replaces the one set by setupDpadItem above).
        listOf(openPlayer, btnPlay, btnNext).forEach { control ->
            val okTracker = OkHoldTracker()
            val priorFocusListener = control.onFocusChangeListener
            control.setOnFocusChangeListener { focusedView, hasFocus ->
                if (!hasFocus) okTracker.reset()
                priorFocusListener?.onFocusChange(focusedView, hasFocus)
            }
            control.setOnKeyListener { v, keyCode, event ->
                if (DpadKeys.isOk(keyCode)) {
                    return@setOnKeyListener okTracker.onOkKey(event, onClick = { v.performClick() }, onHold = null)
                }
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        val handler = onFocusUp
                        if (handler != null) {
                            handler()
                        } else if (focusUpTargetId != View.NO_ID) {
                            root.findViewById<View?>(focusUpTargetId)?.requestFocus()
                        }
                        true
                    }
                    else -> false
                }
            }
            if (focusUpTargetId != View.NO_ID) {
                control.nextFocusUpId = focusUpTargetId
            }
        }

        return this
    }

    fun bind(
        track: Track?,
        isPlaying: Boolean,
        positionMs: Long
    ) {
        // Nothing to show — hide the whole bar rather than a dead-looking
        // "No track playing" strip the user can't act on.
        if (track == null) {
            root.visibility = View.GONE
            boundTrack = null
            Glide.with(root).clear(art)
            return
        }
        root.visibility = View.VISIBLE

        if (track != boundTrack) {
            val previous = boundTrack
            boundTrack = track
            title.text = track.title
            artist.text = track.artist
            openPlayer.contentDescription = root.context.getString(
                R.string.cd_mini_player_with_track, track.title, track.artist)
            if (previous?.albumArtUri != track.albumArtUri) {
                Glide.with(root).load(track.albumArtUri).override(72, 72)
                    .placeholder(R.drawable.ic_music_note).error(R.drawable.ic_music_note)
                    .fallback(R.drawable.ic_music_note).into(art)
            }
            progress.max = track.duration.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
        }
        setPosition(positionMs)
        setPlaying(isPlaying)
    }

    fun setPlaying(isPlaying: Boolean) {
        btnPlay.icon = ContextCompat.getDrawable(
            root.context,
            if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play
        )
        btnPlay.contentDescription = root.context.getString(
            if (isPlaying) R.string.cd_pause else R.string.cd_play
        )
    }

    fun setPosition(positionMs: Long) {
        val max = progress.max.coerceAtLeast(1)
        progress.progress = positionMs.coerceIn(0L, max.toLong()).toInt()
    }
}
