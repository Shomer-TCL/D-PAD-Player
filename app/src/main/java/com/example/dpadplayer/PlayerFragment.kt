package com.example.dpadplayer

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import android.net.Uri
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.preference.PreferenceManager
import com.bumptech.glide.Glide
import com.example.dpadplayer.dpad.PageMenuHost


/**
 * Native keypad now-playing surface. Physical key dispatch is owned by MainActivity,
 * not whichever touch control happened to gain focus. Its labelled Options menu
 * preserves the secondary controls without crowding the 240×320 display.
 */
class PlayerFragment : Fragment(), PageMenuHost {
    private val viewModel: MusicViewModel by activityViewModels()
    private lateinit var albumArt: ImageView
    private lateinit var tvTitle: TextView
    private lateinit var tvArtist: TextView
    private lateinit var tvAlbum: TextView
    private lateinit var tvTrackCounter: TextView
    private lateinit var tvSleepTimerStatus: TextView
    private lateinit var tvModes: TextView
    private lateinit var tvPosition: TextView
    private lateinit var tvDuration: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var btnPlay: ImageView
    private lateinit var prevHint: TextView
    private lateinit var nextHint: TextView
    private var seekBarDragging = false
    private var boundArt: Uri? = null
    private var volumeRevision = 0L
    private var showingVolume = false

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.fragment_player, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        albumArt = view.findViewById(R.id.album_art)
        tvTitle = view.findViewById(R.id.tv_title)
        tvArtist = view.findViewById(R.id.tv_artist)
        tvAlbum = view.findViewById(R.id.tv_album)
        tvTrackCounter = view.findViewById(R.id.tv_track_counter)
        tvSleepTimerStatus = view.findViewById(R.id.tv_sleep_timer_status)
        tvModes = view.findViewById(R.id.tv_playback_modes)
        tvPosition = view.findViewById(R.id.tv_position)
        tvDuration = view.findViewById(R.id.tv_duration)
        seekBar = view.findViewById(R.id.seek_bar)
        btnPlay = view.findViewById(R.id.btn_play)
        prevHint = view.findViewById(R.id.tv_prev_hint)
        nextHint = view.findViewById(R.id.tv_next_hint)
        boundArt = null
        showingVolume = false
        volumeRevision++
        seekBarDragging = false
        btnPlay.setOnClickListener { (activity as? MainActivity)?.togglePlayPause() }
        view.findViewById<View>(R.id.btn_prev).apply {
            setOnClickListener { (activity as? MainActivity)?.sendCmd("PREV") }
            setOnLongClickListener { (activity as? MainActivity)?.sendCmd("SEEK_BWD"); true }
        }
        view.findViewById<View>(R.id.btn_next).apply {
            setOnClickListener { (activity as? MainActivity)?.sendCmd("NEXT") }
            setOnLongClickListener { (activity as? MainActivity)?.sendCmd("SEEK_FWD"); true }
        }
        view.findViewById<View>(R.id.btn_volume_up).setOnClickListener { (activity as? MainActivity)?.adjustMusicVolume(true) }
        view.findViewById<View>(R.id.btn_volume_down).setOnClickListener { (activity as? MainActivity)?.adjustMusicVolume(false) }
        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(sb: SeekBar) { seekBarDragging = true }
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) tvPosition.text = formatMusicTime(progress.toLong())
            }
            override fun onStopTrackingTouch(sb: SeekBar) {
                seekBarDragging = false
                (activity as? MainActivity)?.seekTo(sb.progress.toLong())
            }
        })
        viewModel.currentIndex.observe(viewLifecycleOwner) { refreshNowPlaying() }
        viewModel.queue.observe(viewLifecycleOwner) { refreshNowPlaying() }
        viewModel.isPlaying.observe(viewLifecycleOwner) {
            btnPlay.setImageResource(if (it) R.drawable.ic_pause else R.drawable.ic_play)
            btnPlay.contentDescription = getString(if (it) R.string.cd_pause else R.string.cd_play)
        }
        viewModel.position.observe(viewLifecycleOwner) { pos ->
            if (!seekBarDragging) {
                val clamped = pos.coerceIn(0L, seekBar.max.toLong()).toInt()
                // The service ticks at 500ms. Redrawing a second-level label twice
                // and emitting an accessibility change for unchanged text is wasted work.
                val displayed = formatMusicTime(pos)
                if (tvPosition.text.toString() != displayed) tvPosition.text = displayed
                if (seekBar.progress != clamped &&
                    (viewModel.isPlaying.value != true ||
                     kotlin.math.abs(seekBar.progress.toLong() - clamped.toLong()) >= 1000L ||
                     clamped == seekBar.max)) {
                    seekBar.progress = clamped
                }
            }
        }
        viewModel.repeatMode.observe(viewLifecycleOwner) { updateModes() }
        viewModel.shuffleOn.observe(viewLifecycleOwner) { updateModes() }
        viewModel.sleepTimerRemainingMs.observe(viewLifecycleOwner) { refreshSleepTimerStatus(it) }
    }

    override fun onResume() {
        super.onResume()
        view?.requestFocus()
        refreshNowPlaying()
        updateModes()
        refreshSleepTimerStatus((activity as? MainActivity)?.sleepTimerRemainingMs() ?: -1L)
        val seconds = (configuredSeekStepMs() / 1000L).toInt()
        prevHint.text = getString(R.string.native_prev_hint, seconds)
        nextHint.text = getString(R.string.native_next_hint, seconds)
        view?.findViewById<View>(R.id.btn_prev)?.contentDescription =
            getString(R.string.native_prev_description) + "; " + getString(R.string.cd_skip_back_seconds, seconds)
        view?.findViewById<View>(R.id.btn_next)?.contentDescription =
            getString(R.string.native_next_description) + "; " + getString(R.string.cd_skip_forward_seconds, seconds)
    }

    private fun shuffleLabel() = getString(if (viewModel.shuffleOn.value == true) R.string.cd_shuffle_on else R.string.cd_shuffle_off)
    private fun repeatLabel() = getString(when (viewModel.repeatMode.value) {
        MusicViewModel.REPEAT_ALL -> R.string.cd_repeat_all
        MusicViewModel.REPEAT_ONE -> R.string.cd_repeat_one
        else -> R.string.cd_repeat_off
    })

    private fun updateModes() {
        tvModes.text = getString(R.string.native_modes, shuffleLabel(), repeatLabel(),
            "%sx".format((activity as? MainActivity)?.playbackSpeed() ?: 1.0f))
    }

    override fun showPageMenu(): Boolean {
        val host = activity as? MainActivity ?: return false
        if (view == null) return false
        val choices = arrayOf(
            getString(R.string.cd_view_queue), shuffleLabel(), repeatLabel(),
            getString(R.string.cd_sleep_timer), getString(R.string.cd_playback_speed),
            getString(R.string.cd_equalizer), getString(R.string.native_details)
        )
        android.app.AlertDialog.Builder(requireContext())
            .setTitle(R.string.native_options)
            .setItems(choices) { _, which ->
                when (which) {
                    0 -> host.openQueue()
                    1 -> host.toggleShuffle()
                    2 -> host.cycleRepeat()
                    3 -> showSleepTimerDialog()
                    4 -> showPlaybackSpeedDialog()
                    5 -> host.openEqualizer()
                    6 -> host.currentTrack()?.let(host::showTrackDetails)
                        ?: host.showMessage(getString(R.string.msg_no_track_playing))
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        return true
    }

    private fun refreshNowPlaying() {
        val track = (activity as? MainActivity)?.currentTrack()
        tvTitle.text = track?.title ?: getString(R.string.msg_no_track_playing)
        tvArtist.text = track?.artist.orEmpty()
        tvAlbum.text = track?.album.orEmpty()
        tvDuration.text = formatMusicTime(track?.duration ?: 0L)
        seekBar.max = (track?.duration ?: 0L).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
        if (!showingVolume) updateTrackCounter()
        val uri = track?.albumArtUri
        if (uri != boundArt) {
            boundArt = uri
            Glide.with(this).load(uri).override(96, 96)
                .placeholder(R.drawable.ic_music_note).error(R.drawable.ic_music_note)
                .fallback(R.drawable.ic_music_note).into(albumArt)
        }
    }

    private fun updateTrackCounter() {
        val total = viewModel.queue.value?.size ?: 0
        val idx = viewModel.currentIndex.value ?: -1
        tvTrackCounter.text = if (total > 0 && idx in 0 until total) "${idx + 1} / $total" else ""
    }

    internal fun showVolume(current: Int, max: Int) {
        val owner = view ?: return
        val revision = ++volumeRevision
        showingVolume = true
        tvTrackCounter.text = getString(R.string.native_volume_status, current, max)
        owner.postDelayed({
            if (view === owner && volumeRevision == revision) {
                showingVolume = false
                updateTrackCounter()
            }
        }, 1400)
    }

    private fun showPlaybackSpeedDialog() {
        val activity = activity as? MainActivity ?: return
        val options = arrayOf("0.75x", "1.00x", "1.25x", "1.50x")
        val values = floatArrayOf(0.75f, 1.0f, 1.25f, 1.5f)
        val current = activity.playbackSpeed()
        val selected = values.indices.minByOrNull { kotlin.math.abs(values[it] - current) } ?: 1
        android.app.AlertDialog.Builder(requireContext())
            .setTitle(R.string.dialog_speed_title)
            .setSingleChoiceItems(options, selected) { dialog, which ->
                activity.setPlaybackSpeed(values[which])
                updateModes()
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showSleepTimerDialog() {
        val activity = activity as? MainActivity ?: return
        val context = requireContext()
        val options = arrayOf(
            getString(R.string.dialog_sleep_timer_off),
            getString(R.string.dialog_sleep_timer_minutes, 15),
            getString(R.string.dialog_sleep_timer_minutes, 30),
            getString(R.string.dialog_sleep_timer_minutes, 45),
            getString(R.string.dialog_sleep_timer_minutes, 60)
        )
        val values = longArrayOf(0L, 15L * 60_000L, 30L * 60_000L, 45L * 60_000L, 60L * 60_000L)
        android.app.AlertDialog.Builder(context)
            .setTitle(R.string.dialog_sleep_timer_title)
            .setItems(options) { _, which ->
                val value = values[which]
                if (value <= 0L) activity.cancelSleepTimer() else activity.startSleepTimer(value)
            }
            .show()
    }

    private fun refreshSleepTimerStatus(remainingMs: Long) {
        tvSleepTimerStatus.visibility = if (remainingMs > 0) View.VISIBLE else View.GONE
        val seconds = (remainingMs / 1000L).coerceAtLeast(0)
        tvSleepTimerStatus.text = getString(R.string.sleep_timer_status, seconds / 60, seconds % 60)
    }

    private fun configuredSeekStepMs(): Long =
        PreferenceManager.getDefaultSharedPreferences(requireContext())
            .getString("seek_step", "15000")?.toLongOrNull() ?: 15_000L
}
