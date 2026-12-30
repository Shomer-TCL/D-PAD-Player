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
        volumeControlStream = android.media.AudioManager.STREAM_MUSIC

        // Apply saved accent + night mode before inflating
        val prefs = PreferenceManager.getDefaultSharedPreferences(this)
        SettingsFragment.applyTheme(SettingsFragment.savedTheme(prefs))
        setTheme(SettingsFragment.accentThemeRes(prefs.getString("accent", "shomer") ?: "shomer"))

        drawnNight = isNight()

        setContentView(R.layout.activity_main)
        PlaceKeeper.restore(this, savedInstanceState)
        installSoftkeys()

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
        nativePresses.clear()
        cancelPlayerArrow()
        val connection = registeredConnection
        registeredConnection = null
        detachPlaybackCallbacks()
        if (connection != null) unbindService(connection)
        super.onStop()
    }

    // ── Fragment navigation ────────────────────────────────────────────────────

    /** Immediate native navigation, no offscreen animation work. */
    private fun beginHorizontalTransaction(): FragmentTransaction =
        supportFragmentManager.beginTransaction().setReorderingAllowed(true)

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
        if (!hasFocus) {
            pendingBackPress = pendingBackPress?.copy(entryId = null)
            nativePresses.clear()
            cancelPlayerArrow()
        } else {
            redrawIfLookChanged()
            (supportFragmentManager.findFragmentById(R.id.fragment_container) as? HomeFragment)
                ?.ensureInitialKeypadFocus()
        }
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
        // Another physical key owns the interaction now; never let a held
        // seek fire after Back, Options, volume, or a different direction.
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 &&
            playerArrowOwner?.let { it.identity.code != event.keyCode } == true) cancelPlayerArrow()
        // Own both halves of a physical Back press when navigating the app stack.
        if (event.keyCode == KeyEvent.KEYCODE_BACK && handleStackBack(event)) return true
        // The fixed labels and physical actions share the same dispatch. Player transport
        // keys are native commands, not focus movement across touchscreen icon buttons.
        val screen = supportFragmentManager.findFragmentById(R.id.fragment_container)
        if (screen is HomeFragment && DpadKeys.isOk(event.keyCode) &&
            event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            screen.ensureInitialKeypadFocus()
        }
        if (handleNativeKey(event, screen)) return true
        // Dispatch queue reordering before the focused row's own key listener.
        val queue = supportFragmentManager.findFragmentById(R.id.fragment_container) as? QueueFragment
        if (queue?.handleQueueKey(event) == true) return true

        // Left/Right inside the Library pages switch tabs.
        if (libraryFragment()?.handleTabKey(event) == true) return true

        return super.dispatchKeyEvent(event)
    }

    private data class NativePress(
        val device: Int, val downTime: Long, val owner: androidx.fragment.app.Fragment?,
        val ownerView: View?, val focus: View?
    )
    private val nativePresses = mutableMapOf<Int, NativePress>()

    private data class PlayerArrowOwner(
        val identity: NativeArrowHold.Identity,
        val screen: PlayerFragment,
        val screenView: View
    )
    private val arrowHold = NativeArrowHold(android.view.ViewConfiguration.getLongPressTimeout().toLong())
    private val arrowTimer = android.os.Handler(android.os.Looper.getMainLooper())
    private var playerArrowOwner: PlayerArrowOwner? = null

    private val runArrowHold = Runnable {
        val owner = playerArrowOwner
        if (owner != null && arrowOwnerCurrent(owner)) {
            arrowHold.hold(owner.identity, android.os.SystemClock.uptimeMillis(), force = true)
                ?.let(::performTransport)
        } else cancelPlayerArrow()
    }

    private fun arrowOwnerCurrent(owner: PlayerArrowOwner): Boolean =
        hasWindowFocus() && !supportFragmentManager.isStateSaved && owner.screen.isResumed &&
            owner.screen.view === owner.screenView &&
            supportFragmentManager.findFragmentById(R.id.fragment_container) === owner.screen

    private fun cancelPlayerArrow() {
        arrowTimer.removeCallbacks(runArrowHold)
        playerArrowOwner = null
        arrowHold.reset()
    }

    private fun handlePlayerArrow(event: KeyEvent, screen: PlayerFragment): Boolean {
        val identity = NativeArrowHold.Identity(event.keyCode, event.deviceId, event.downTime)
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            cancelPlayerArrow()
            nativePresses.clear()
            val screenView = screen.view ?: return true
            if (hasWindowFocus() && !event.isCanceled && screen.isResumed) {
                val owner = PlayerArrowOwner(identity, screen, screenView)
                playerArrowOwner = owner
                arrowHold.begin(identity)
                // Some keypad drivers only send down and up. Timer ensures a real
                // held key seeks even when the hardware omits intermediate repeats.
                arrowTimer.postDelayed(runArrowHold, android.view.ViewConfiguration.getLongPressTimeout().toLong())
            }
            return true
        }
        val owner = playerArrowOwner ?: return true
        if (owner.identity != identity) return true
        if (!arrowOwnerCurrent(owner) || event.isCanceled) {
            cancelPlayerArrow()
            return true
        }
        when (event.action) {
            KeyEvent.ACTION_DOWN -> if (event.repeatCount > 0) {
                arrowHold.hold(identity, event.eventTime, event.isLongPress)?.let(::performTransport)
            }
            KeyEvent.ACTION_UP -> {
                val command = arrowHold.release(identity, event.eventTime, event.isCanceled)
                cancelPlayerArrow()
                command?.let(::performTransport)
            }
        }
        return true
    }

    private fun ownNativePress(event: KeyEvent, screen: androidx.fragment.app.Fragment?,
                               focusSensitive: Boolean, action: () -> Unit): Boolean {
        val code = event.keyCode
        when (event.action) {
            KeyEvent.ACTION_DOWN -> if (event.repeatCount == 0) {
                // A different press invalidates pending actions rather than replaying them on another screen.
                nativePresses.clear()
                if (hasWindowFocus() && !event.isCanceled) nativePresses[code] = NativePress(
                    event.deviceId, event.downTime, screen, screen?.view,
                    if (focusSensitive) currentFocus else null)
            }
            KeyEvent.ACTION_UP -> {
                val press = nativePresses.remove(code)
                if (press != null && press.device == event.deviceId && press.downTime == event.downTime &&
                    press.owner === screen && press.ownerView === screen?.view &&
                    (!focusSensitive || press.focus === currentFocus) && !event.isCanceled &&
                    hasWindowFocus() && !supportFragmentManager.isStateSaved) action()
            }
        }
        return true
    }

    private fun handleNativeKey(event: KeyEvent, screen: androidx.fragment.app.Fragment?): Boolean {
        val code = event.keyCode
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 &&
            nativePresses.isNotEmpty() && code !in nativePresses) nativePresses.clear()
        // Media keys retain their original immediate initial-down behavior. Route
        // here BEFORE the player orphan-release guard: otherwise a media key's
        // armed up event was swallowed and no command was ever executed.
        val media = NativeMusicKeys.mediaCommand(code)
        if (media != null) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 &&
                !event.isCanceled && hasWindowFocus()) performTransport(media)
            return true
        }
        if (DpadKeys.isTextField(currentFocus) && code !in nativePresses) return false
        if (DpadKeys.isMenu(code)) return ownNativePress(event, screen, screen !is PlayerFragment) { openMenuForFocus() }
        if (code == KeyEvent.KEYCODE_SOFT_RIGHT) return ownNativePress(event, screen, false) { rightSoftAction() }
        if (screen is ArtistDetailFragment &&
            (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT)) {
            return ownNativePress(event, screen, false) { screen.selectSongs(code == KeyEvent.KEYCODE_DPAD_RIGHT) }
        }
        if (screen is PlayerFragment && NativeMusicKeys.isHorizontalArrow(code)) {
            return handlePlayerArrow(event, screen)
        }
        val transport = if (screen is PlayerFragment) NativeMusicKeys.playerCommand(code) else null
        if (transport != null) return ownNativePress(event, screen, false) { performTransport(transport) }
        // A player press that began before a navigation change must not select a library row.
        if (code in nativePresses) {
            if (event.action == KeyEvent.ACTION_UP) nativePresses.remove(code)
            return true
        }
        return false
    }

    private fun performTransport(command: String) {
        when (command) {
            "TOGGLE" -> togglePlayPause()
            "VOLUME_UP" -> adjustMusicVolume(true)
            "VOLUME_DOWN" -> adjustMusicVolume(false)
            else -> sendCmd(command)
        }
    }

    /** Adjust the media stream without a focus-stealing system overlay. The player
     * briefly shows the real volume index in its own header. */
    internal fun adjustMusicVolume(up: Boolean) {
        val audio = getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager ?: return
        try {
            audio.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC,
                if (up) android.media.AudioManager.ADJUST_RAISE else android.media.AudioManager.ADJUST_LOWER, 0)
            val current = audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
            val max = audio.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
            (supportFragmentManager.findFragmentById(R.id.fragment_container) as? PlayerFragment)
                ?.showVolume(current, max)
        } catch (_: SecurityException) {
            showMessage(getString(R.string.native_volume_unavailable))
        }
    }

    private fun installSoftkeys() {
        findViewById<View>(R.id.soft_left).setOnClickListener { openMenuForFocus() }
        findViewById<View>(R.id.soft_center).setOnClickListener {
            if (isPlayerVisible()) togglePlayPause() else currentFocus?.performClick()
        }
        findViewById<View>(R.id.soft_right).setOnClickListener { rightSoftAction() }
        supportFragmentManager.addOnBackStackChangedListener {
            if (playerArrowOwner?.let { !arrowOwnerCurrent(it) } == true) cancelPlayerArrow()
            updateSoftkeys()
        }
        supportFragmentManager.registerFragmentLifecycleCallbacks(
            object : androidx.fragment.app.FragmentManager.FragmentLifecycleCallbacks() {
                override fun onFragmentResumed(fm: androidx.fragment.app.FragmentManager,
                                               f: androidx.fragment.app.Fragment) {
                    updateSoftkeys()
                }
            }, false)
        viewModel.isPlaying.observe(this) { updateSoftkeys() }
        updateSoftkeys()
    }

    private fun updateSoftkeys() {
        val screen = supportFragmentManager.findFragmentById(R.id.fragment_container)
        findViewById<android.widget.TextView>(R.id.soft_left).setText(R.string.native_options)
        findViewById<android.widget.TextView>(R.id.soft_center).setText(
            if (screen is PlayerFragment) {
                if (viewModel.isPlaying.value == true) R.string.cd_pause else R.string.cd_play
            } else R.string.native_select)
        findViewById<android.widget.TextView>(R.id.soft_right).setText(
            when (screen) {
                is PlayerFragment -> R.string.native_queue
                is HomeFragment -> R.string.native_player
                else -> R.string.cd_back
            })
    }

    private fun rightSoftAction() {
        when (supportFragmentManager.findFragmentById(R.id.fragment_container)) {
            is PlayerFragment -> openQueue()
            is HomeFragment -> openPlayer()
            else -> onBackPressedDispatcher.onBackPressed()
        }
    }

    /** Contextual row actions, then section actions, then a useful common page menu. */
    private fun openMenuForFocus(): Boolean {
        val focused = currentFocus
        val row = focused?.let { listRowOf(it) }
        val rowMenu = row?.findViewById<View?>(R.id.btn_track_menu)
        if (rowMenu != null && rowMenu.visibility == View.VISIBLE) return rowMenu.performClick()
        val screen = supportFragmentManager.findFragmentById(R.id.fragment_container)
        if (screen is PageMenuHost && screen.isVisible && screen.showPageMenu()) return true
        val choices = mutableListOf<Pair<Int, () -> Unit>>(
            R.string.native_player to { openPlayer() },
            R.string.native_queue to { openQueue() },
            R.string.menu_settings to { openSettings() },
            R.string.native_rescan to { rescanLibrary() }
        )
        if (screen is LibraryFragment) {
            choices.add(0, R.string.native_search to { screen.openSearchDialog() })
            choices.add(1, R.string.native_sections to { screen.showTabPicker() })
        }
        focused?.contentDescription?.takeIf { it.isNotBlank() }?.toString()?.let { label ->
            choices.add(0, R.string.native_label_details to { showTextDetails(R.string.native_label_details, label) })
        }
        android.app.AlertDialog.Builder(this).setTitle(R.string.native_options)
            .setItems(choices.map { getString(it.first) }.toTypedArray()) { _, index -> choices[index].second() }
            .setNegativeButton(android.R.string.cancel, null).show()
        return true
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
        bar.setAnchorView(R.id.softkey_bar)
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
        popup.menu.add(0, 4, 0, getString(R.string.native_details))
        val library = libraryFragment()?.takeIf { it.isVisible }
        if (library != null) {
            popup.menu.add(0, 5, 0, getString(R.string.native_search))
            popup.menu.add(0, 6, 0, getString(R.string.native_sections))
        }
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> showAddToPlaylistDialog(track)
                2 -> playNext(track)
                3 -> addToQueue(track)
                4 -> showTrackDetails(track)
                5 -> library?.openSearchDialog()
                6 -> library?.showTabPicker()
            }
            true
        }
        popup.show()
    }

    /** Dialog scrolls with Up/Down and shows the complete text even for truncated compact rows. */
    fun showTrackDetails(track: Track) {
        showTextDetails(R.string.native_details, getString(R.string.native_details_text, track.title,
            track.artist, track.album, track.albumArtist, track.genre, formatMusicTime(track.duration), track.filePath))
    }

    private fun showTextDetails(titleRes: Int, label: String) {
        val details = android.widget.TextView(this).apply {
            text = label
            textSize = 14f
            val pad = (10 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
        }
        val scroll = android.widget.ScrollView(this).apply {
            isFocusable = true
            isFocusableInTouchMode = true
            addView(details)
        }
        android.app.AlertDialog.Builder(this).setTitle(titleRes)
            .setView(scroll).setPositiveButton(android.R.string.ok, null)
            .show().also { scroll.requestFocus() }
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
