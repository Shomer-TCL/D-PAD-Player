package com.example.dpadplayer

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.media.audiofx.AudioEffect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.Settings
import android.view.KeyEvent
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentTransaction
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import com.example.dpadplayer.dpad.DpadKeys
import com.example.dpadplayer.dpad.PageMenuHost
import com.example.dpadplayer.playback.PlaybackService
import com.example.dpadplayer.playback.Track
import com.example.dpadplayer.db.PlaylistEntity
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    val viewModel: MusicViewModel by viewModels()

    override fun attachBaseContext(newBase: Context) {
        val displaySize = PreferenceManager.getDefaultSharedPreferences(newBase)
            .getString("display_size", "default") ?: "default"
        val scale = SettingsFragment.displayScale(displaySize)
        if (scale == 1.0f) {
            super.attachBaseContext(newBase)
            return
        }

        // Only the size is set here: a copy of everything would also pin light or dark.
        val configuration = Configuration().apply {
            densityDpi = (newBase.resources.configuration.densityDpi * scale).roundToInt().coerceAtLeast(120)
        }
        super.attachBaseContext(newBase.createConfigurationContext(configuration))
    }

    // Service binding
    private var service: PlaybackService? = null
    private var registeredConnection: ServiceConnection? = null
    private var callbackOwner: Any? = null

    private fun newConnection(): ServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            if (registeredConnection !== this) return
            val svc = (binder as? PlaybackService.LocalBinder)?.getService() ?: return
            detachPlaybackCallbacks()
            service = svc
            viewModel.tracks.value?.let { tracks ->
                if (svc.tracks.isEmpty() && tracks.isNotEmpty()) svc.tracks.addAll(tracks)
            }
            setupServiceCallbacks()
            viewModel.setQueue(svc.tracks.toList())
            viewModel.setCurrentIndex(svc.currentIndex)
            viewModel.setPlaying(svc.isPlaying)
            viewModel.setPosition(svc.currentPosition)
            viewModel.setShuffleOn(svc.shuffleOn)
            viewModel.setRepeatMode(svc.repeatMode)
        }

        override fun onServiceDisconnected(name: ComponentName) {
            if (registeredConnection !== this) return
            // The registration remains active and Android may reconnect it.
            detachPlaybackCallbacks()
            viewModel.setCurrentIndex(-1)
            viewModel.setQueue(emptyList())
            viewModel.setPlaying(false)
            viewModel.setPosition(0L)
            viewModel.setSleepTimerRemainingMs(-1L)
        }
    }

    private fun detachPlaybackCallbacks() {
        val svc = service
        val owner = callbackOwner
        service = null
        callbackOwner = null
        if (svc == null || owner == null || svc.uiCallbackOwner !== owner) return
        svc.uiCallbackOwner          = null
        svc.onTrackChanged           = null
        svc.onPlaybackStateChanged   = null
        svc.onPositionChanged        = null
        svc.onShuffleChanged         = null
        svc.onRepeatChanged          = null
        svc.onQueueChanged           = null
        svc.onSleepTimerChanged      = null
    }

    private val requestPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
            if (hasStoragePermission()) onPermissionGranted()
            else showStoragePermissionRequiredDialog()
        }

    // ── Lifecycle ──────────────────────────────────────────────────────────────

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Apply saved accent + night mode before inflating
        val prefs = PreferenceManager.getDefaultSharedPreferences(this)
        SettingsFragment.applyTheme(SettingsFragment.savedTheme(prefs))
        setTheme(SettingsFragment.accentThemeRes(prefs.getString("accent", "shomer") ?: "shomer"))

        drawnNight = isNight()

        setContentView(R.layout.activity_main)
        PlaceKeeper.restore(this, savedInstanceState)

        // Show HomeFragment as the root screen
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(R.id.fragment_container, HomeFragment(), TAG_HOME)
                .commit()
        }

        checkPermissionsAndLoad()
    }

    // ── Light / dark while open (configChanges="uiMode") ───────────────────────

    private var drawnNight = false
    private var redrawing = false

    private fun isNight() = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
        Configuration.UI_MODE_NIGHT_YES

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        redrawIfLookChanged()
    }

    /**
     * Rebuilds the screens in the new look, at the same place; the music plays on in its service.
     * With a dialog or menu on top (it has the window focus) this waits until that is closed, so
     * nothing typed or being chosen in it is lost.
     */
    private fun redrawIfLookChanged() {
        if (redrawing || isFinishing || drawnNight == isNight() || !hasWindowFocus()) return
        redrawing = true
        // Posted: a choice just made in the closing dialog is handled first.
        window.decorView.post { recreate() }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (redrawing) PlaceKeeper.save(this, outState)
    }

    override fun onStart() {
        super.onStart()
        Intent(this, PlaybackService::class.java).also { intent ->
            ContextCompat.startForegroundService(this, intent)
            val connection = newConnection()
            registeredConnection = connection
            // Even a false return requires releasing this registration in onStop.
            bindService(intent, connection, BIND_AUTO_CREATE)
        }
    }

    override fun onStop() {
        pendingBackPress = pendingBackPress?.copy(entryId = null)
        val connection = registeredConnection
        registeredConnection = null
        detachPlaybackCallbacks()
        if (connection != null) unbindService(connection)
        super.onStop()
    }

    // ── Fragment navigation ────────────────────────────────────────────────────

    /** Forward navigation enters from the right; popping returns from the left. */
    private fun beginHorizontalTransaction(): FragmentTransaction =
        supportFragmentManager.beginTransaction().setCustomAnimations(
            R.anim.slide_in_right,
            R.anim.slide_out_left,
            R.anim.slide_in_left,
            R.anim.slide_out_right
        )

    fun openLibraryTab(tabIndex: Int) {
        viewModel.activeLibraryTab = tabIndex
        if (supportFragmentManager.findFragmentByTag(TAG_LIBRARY)?.isVisible == true) return
        beginHorizontalTransaction()
            .replace(R.id.fragment_container, LibraryFragment.newInstance(tabIndex), TAG_LIBRARY)
            .addToBackStack(null)
            .commit()
    }

    fun openSettings() {
        if (supportFragmentManager.findFragmentByTag(TAG_SETTINGS)?.isVisible == true) return
        beginHorizontalTransaction()
            .replace(R.id.fragment_container, SettingsFragment(), TAG_SETTINGS)
            .addToBackStack(null)
            .commit()
    }

    fun openPlayer() {
        if (supportFragmentManager.findFragmentByTag(TAG_PLAYER)?.isVisible == true) return
        beginHorizontalTransaction()
            .replace(R.id.fragment_container, PlayerFragment(), TAG_PLAYER)
            .addToBackStack(null)
            .commit()
    }

    fun openAlbumDetail(album: Album) {
        beginHorizontalTransaction()
            .replace(R.id.fragment_container, AlbumDetailFragment.newInstance(album.id), TAG_ALBUM)
            .addToBackStack(null)
            .commit()
    }

    fun openArtistDetail(artist: Artist) {
        beginHorizontalTransaction()
            .replace(R.id.fragment_container, ArtistDetailFragment.newInstance(artist.id), TAG_ARTIST)
            .addToBackStack(null)
            .commit()
    }

    fun openGenreDetail(genre: Genre) {
        beginHorizontalTransaction()
            .replace(R.id.fragment_container, GenreDetailFragment.newInstance(genre.id), TAG_GENRE)
            .addToBackStack(null)
            .commit()
    }

    fun openPlaylistDetail(playlist: PlaylistEntity) {
        beginHorizontalTransaction()
            .replace(R.id.fragment_container, PlaylistDetailFragment.newInstance(playlist.id), TAG_PLAYLIST)
            .addToBackStack(null)
            .commit()
    }

    fun openFolderDetail(folderPath: String) {
        beginHorizontalTransaction()
            .replace(R.id.fragment_container, FolderDetailFragment.newInstance(folderPath), TAG_FOLDER)
            .addToBackStack(null)
            .commit()
    }

    fun openQueue() {
        beginHorizontalTransaction()
            .replace(R.id.fragment_container, QueueFragment(), "queue")
            .addToBackStack(null)
            .commit()
    }

    fun getQueue(): List<Track> {
        return viewModel.queue.value ?: service?.tracks ?: emptyList()
    }

    fun playQueueItem(index: Int) {
        service?.prepareAndPlay(index)
    }

    fun playTracks(tracks: List<Track>, startIndex: Int) {
        service?.playTracks(tracks, startIndex)
    }

    private fun isPlayerVisible() =
        supportFragmentManager.findFragmentByTag(TAG_PLAYER)?.isVisible == true

    // ── D-pad key handling ─────────────────────────────────────────────────────

    private data class BackPress(val deviceId: Int, val downTime: Long, val entryId: Int?)
    private var pendingBackPress: BackPress? = null

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) pendingBackPress = pendingBackPress?.copy(entryId = null)
        else redrawIfLookChanged()
    }

    private fun handleStackBack(event: KeyEvent): Boolean {
        val manager = supportFragmentManager
        val count = manager.backStackEntryCount
        val entryId = if (count == 0) null else manager.getBackStackEntryAt(count - 1).id
        val pending = pendingBackPress
        val matches = pending != null && pending.deviceId == event.deviceId &&
            pending.downTime == event.downTime
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            pendingBackPress = if (entryId == null) null
                else BackPress(event.deviceId, event.downTime, entryId.takeIf { hasWindowFocus() })
            return pendingBackPress != null
        }
        if (!matches) return false
        if (event.action == KeyEvent.ACTION_UP) {
            pendingBackPress = null
            val ownedEntry = pending?.entryId
            if (!event.isCanceled && hasWindowFocus() && !manager.isStateSaved &&
                ownedEntry != null && ownedEntry == entryId
            ) manager.popBackStack()
        }
        return true
    }

    /** When a key was last pressed, on the uptime clock. */
    var lastKeyAt = 0L
        private set

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        lastKeyAt = event.eventTime
        // Own both halves of a physical Back press when navigating the app stack.
        if (event.keyCode == KeyEvent.KEYCODE_BACK && handleStackBack(event)) return true
        // Left soft key / Menu: open the focused row's menu, else the page menu.
        // A focused text field keeps these keys.
        if (DpadKeys.isMenu(event.keyCode) && !DpadKeys.isTextField(currentFocus)) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                openMenuForFocus()
            }
            return true
        }
        // Right soft key: Back, as in the other Shomer apps (no on-screen label; Menu is the left key).
        // A focused text field keeps it.
        if (event.keyCode == KeyEvent.KEYCODE_SOFT_RIGHT && !DpadKeys.isTextField(currentFocus)) {
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled && hasWindowFocus()) {
                onBackPressedDispatcher.onBackPressed()
            }
            return true
        }
        // Dispatch queue reordering before the focused row's own key listener.
        val queue = supportFragmentManager.findFragmentById(R.id.fragment_container) as? QueueFragment
        if (queue?.handleQueueKey(event) == true) return true

        // Left/Right inside the Library pages switch tabs.
        if (libraryFragment()?.handleTabKey(event) == true) return true

        if (event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                // Media keys work from any screen
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { togglePlayPause(); return true }
                KeyEvent.KEYCODE_MEDIA_NEXT       -> { sendCmd("NEXT"); return true }
                KeyEvent.KEYCODE_MEDIA_PREVIOUS   -> { sendCmd("PREV"); return true }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    /**
     * Row menu first: if focus sits in a list row that has a ⋮ menu button, press it.
     * Otherwise ask the visible screen for its page menu. Otherwise do nothing.
     */
    private fun openMenuForFocus(): Boolean {
        val focused = currentFocus
        val row = focused?.let { listRowOf(it) }
        val rowMenu = row?.findViewById<View?>(R.id.btn_track_menu)
        if (rowMenu != null && rowMenu.visibility == View.VISIBLE) {
            return rowMenu.performClick()
        }
        val screen = supportFragmentManager.findFragmentById(R.id.fragment_container)
        if (screen != null && screen.isVisible && screen is PageMenuHost) {
            return screen.showPageMenu()
        }
        return false
    }

    /** The direct child of the nearest RecyclerView that contains [view], if any. */
    private fun listRowOf(view: View): View? {
        var child: View = view
        var parent = child.parent
        while (parent is View) {
            if (parent is RecyclerView) return child
            child = parent
            parent = child.parent
        }
        return null
    }

    // ── Public API for fragments ───────────────────────────────────────────────

    /**
     * Single feedback entry point so every message gets the same placement,
     * duration and optional Undo affordance instead of a mix of Toasts.
     */
    fun showMessage(
        text: CharSequence,
        actionLabel: CharSequence? = null,
        action: (() -> Unit)? = null
    ) {
        val bar = Snackbar.make(findViewById(android.R.id.content), text, Snackbar.LENGTH_LONG)
        if (actionLabel != null && action != null) {
            bar.setAction(actionLabel) { action() }
        }
        bar.show()
    }

    fun togglePlayPause() {
        service?.togglePlayback()
    }

    fun playTrack(index: Int) {
        service?.prepareAndPlay(index)
    }

    fun seekTo(posMs: Long) {
        service?.seekTo(posMs)
    }

    fun currentTrack(): Track? {
        val svc = service ?: return null
        if (svc.tracks.isEmpty()) return null
        val idx = svc.currentIndex
        return if (idx >= 0 && idx < svc.tracks.size) svc.tracks[idx] else null
    }

    fun toggleShuffle() {
        val svc = service ?: return
        svc.toggleShuffle()
        showMessage(getString(if (svc.shuffleOn) R.string.msg_shuffle_on else R.string.msg_shuffle_off))
    }

    fun playNext(track: Track) {
        val playback = service ?: run {
            showMessage(getString(R.string.msg_playback_unavailable))
            return
        }
        playback.playNextTrack(track)
        showMessage(getString(R.string.msg_playing_next, track.title))
    }

    fun addToQueue(track: Track) {
        val playback = service ?: run {
            showMessage(getString(R.string.msg_playback_unavailable))
            return
        }
        playback.enqueueTrack(track)
        showMessage(getString(R.string.msg_added_to_queue, track.title))
    }

    fun setPlaybackSpeed(speed: Float) {
        service?.setPlaybackSpeed(speed)
    }

    fun playbackSpeed(): Float = service?.getPlaybackSpeed() ?: 1.0f

    fun startSleepTimer(durationMs: Long) {
        service?.startSleepTimer(durationMs)
    }

    fun cancelSleepTimer() {
        service?.cancelSleepTimer()
    }

    fun sleepTimerRemainingMs(): Long = service?.sleepTimerRemainingMs() ?: -1L

    fun moveQueueItem(
        from: Int, to: Int, source: Track, destination: Track, onAccepted: () -> Unit
    ): Boolean {
        return service?.moveQueueItem(from, to, source, destination, onAccepted) == true
    }

    fun openEqualizer() {
        val sessionId = service?.audioSessionId ?: return

        if (sessionId <= 0) {
            showMessage(getString(R.string.msg_equalizer_unavailable))
            return
        }

        val intent = Intent(AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL).apply {
            putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sessionId)
            putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
            putExtra(AudioEffect.EXTRA_PACKAGE_NAME, packageName)
        }
        if (intent.resolveActivity(packageManager) != null) {
            startActivity(intent)
        } else {
            showMessage(getString(R.string.msg_no_system_equalizer))
        }
    }

    fun showTrackMenu(anchor: android.view.View, track: Track) {
        val popup = android.widget.PopupMenu(this, anchor)
        popup.menu.add(0, 1, 0, getString(R.string.menu_add_to_playlist))
        popup.menu.add(0, 2, 0, getString(R.string.menu_play_next))
        popup.menu.add(0, 3, 0, getString(R.string.menu_add_to_queue))
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> showAddToPlaylistDialog(track)
                2 -> playNext(track)
                3 -> addToQueue(track)
            }
            true
        }
        popup.show()
    }

    private fun showAddToPlaylistDialog(track: Track) {
        val playlists = viewModel.playlists.value ?: emptyList()
        if (playlists.isEmpty()) {
            showCreateAndAddDialog(track)
            return
        }
        val options = (playlists.map { it.name } + listOf(getString(R.string.menu_new_playlist_with_plus))).toTypedArray()
        android.app.AlertDialog.Builder(this)
            .setTitle(R.string.dialog_add_to_playlist_title)
            .setItems(options) { _, which ->
                if (which < playlists.size) {
                    val target = playlists[which]
                    lifecycleScope.launch {
                        val added = viewModel.addTracksToPlaylist(target.id, listOf(track))
                        if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
                            showMessage(if (added) getString(R.string.msg_added_to_playlist, target.name)
                                else getString(R.string.msg_playlist_change_failed))
                        }
                    }
                } else {
                    showCreateAndAddDialog(track)
                }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun showCreateAndAddDialog(track: Track) {
        val editText = android.widget.EditText(this)
        editText.hint = getString(R.string.hint_playlist_name)
        editText.requestFocus()
        android.app.AlertDialog.Builder(this)
            .setTitle(R.string.dialog_new_playlist_title)
            .setView(editText)
            .setPositiveButton(R.string.action_create) { _, _ ->
                val name = editText.text.toString().trim()
                if (name.isNotEmpty()) {
                    lifecycleScope.launch {
                        val created = viewModel.createPlaylist(name, listOf(track))
                        if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
                            showMessage(if (created) getString(R.string.msg_playlist_created, name)
                                else getString(R.string.msg_playlist_change_failed))
                        }
                    }
                }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    fun cycleRepeat() {
        val svc = service ?: return
        svc.cycleRepeat()
        val msg = when (svc.repeatMode) {
            1 -> R.string.msg_repeat_all
            2 -> R.string.msg_repeat_one
            else -> R.string.msg_repeat_off
        }
        showMessage(getString(msg))
    }

    fun sendCmd(cmd: String) {
        val action = when (cmd) {
            "PLAY"     -> PlaybackService.COMMAND_PLAY
            "PAUSE"    -> PlaybackService.COMMAND_PAUSE
            "NEXT"     -> PlaybackService.COMMAND_NEXT
            "PREV"     -> PlaybackService.COMMAND_PREV
            "SEEK_FWD" -> PlaybackService.COMMAND_SEEK_FWD
            "SEEK_BWD" -> PlaybackService.COMMAND_SEEK_BWD
            else       -> return
        }
        startService(Intent(this, PlaybackService::class.java).also { it.action = action })
    }

    // ── Service callbacks ──────────────────────────────────────────────────────

    private fun setupServiceCallbacks() {
        val svc = service ?: return
        val owner = Any()
        callbackOwner = owner
        svc.uiCallbackOwner = owner
        fun current() = service === svc && callbackOwner === owner && svc.uiCallbackOwner === owner
        svc.onTrackChanged = { index ->
            runOnUiThread {
                if (!current()) return@runOnUiThread
                viewModel.setCurrentIndex(index)
            }
        }
        svc.onPlaybackStateChanged = { isPlaying ->
            runOnUiThread {
                if (!current()) return@runOnUiThread
                viewModel.setPlaying(isPlaying)
            }
        }
        svc.onPositionChanged = { pos ->
            runOnUiThread {
                if (!current()) return@runOnUiThread
                viewModel.setPosition(pos)
            }
        }
        svc.onShuffleChanged = { on ->
            runOnUiThread {
                if (!current()) return@runOnUiThread
                viewModel.setShuffleOn(on)
            }
        }
        svc.onRepeatChanged = { mode ->
            runOnUiThread {
                if (!current()) return@runOnUiThread
                viewModel.setRepeatMode(mode)
            }
        }
        svc.onQueueChanged = { q ->
            runOnUiThread {
                if (!current()) return@runOnUiThread
                viewModel.setQueue(q)
            }
        }
        svc.onSleepTimerChanged = { remaining ->
            runOnUiThread {
                if (!current()) return@runOnUiThread
                viewModel.setSleepTimerRemainingMs(remaining)
            }
        }
        viewModel.setSleepTimerRemainingMs(svc.sleepTimerRemainingMs())
    }

    // ── Permissions ────────────────────────────────────────────────────────────

    private fun checkPermissionsAndLoad() {
        val permissions = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.READ_MEDIA_AUDIO)
                add(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
        }.toTypedArray()

        val storageGranted = hasStoragePermission()
        if (storageGranted) {
            onPermissionGranted()
            // Still request notifications if missing, without blocking the scan
            val notifPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
                Manifest.permission.POST_NOTIFICATIONS else null
            if (notifPermission != null &&
                ContextCompat.checkSelfPermission(this, notifPermission) != PackageManager.PERMISSION_GRANTED) {
                requestPermissionLauncher.launch(arrayOf(notifPermission))
            }
        } else {
            requestPermissionLauncher.launch(permissions)
        }
    }

    private fun showStoragePermissionRequiredDialog() {
        android.app.AlertDialog.Builder(this)
            .setTitle(R.string.dialog_storage_permission_title)
            .setMessage(R.string.dialog_storage_permission_message)
            .setPositiveButton(R.string.action_open_settings) { _, _ ->
                val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.fromParts("package", packageName, null)
                }
                startActivity(intent)
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun hasStoragePermission(): Boolean {
        val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
            Manifest.permission.READ_MEDIA_AUDIO
        else
            Manifest.permission.READ_EXTERNAL_STORAGE
        return ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED
    }

    private fun onPermissionGranted(reportSuccess: Boolean = false) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(this)
        val sortOrder = prefs.getString("sort_order", "title") ?: "title"
        viewModel.loadTracks(sortOrder) { count ->
            if (isFinishing || !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
                return@loadTracks
            }
            if (count == null) showMessage(getString(R.string.scan_failed))
            else if (reportSuccess) showMessage(getString(R.string.scan_complete, count))
        }
    }

    fun rescanLibrary() {
        if (hasStoragePermission()) {
            showMessage(getString(R.string.msg_rescanning_library))
            onPermissionGranted(reportSuccess = true)
        } else {
            checkPermissionsAndLoad()
        }
    }

    // ── Helpers ────────────────────────────────────────────────────────────────

    private fun libraryFragment() =
        supportFragmentManager.findFragmentByTag(TAG_LIBRARY) as? LibraryFragment

    private fun isDescendantOf(view: android.view.View, parent: android.view.View): Boolean {
        var v: android.view.View? = view
        while (v != null) {
            if (v === parent) return true
            v = v.parent as? android.view.View
        }
        return false
    }

    companion object {
        const val TAG_HOME     = "home"
        const val TAG_LIBRARY  = "library"
        const val TAG_PLAYER   = "player"
        const val TAG_SETTINGS = "settings"
        const val TAG_ALBUM    = "album"
        const val TAG_PLAYLIST = "playlist"
        const val TAG_ARTIST   = "artist"
        const val TAG_GENRE    = "genre"
        const val TAG_FOLDER   = "folder"
    }
}
