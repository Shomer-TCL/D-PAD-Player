package com.example.dpadplayer.playback

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.media.app.NotificationCompat.MediaStyle
import androidx.media.session.MediaButtonReceiver
import androidx.preference.PreferenceManager
import com.example.dpadplayer.MainActivity
import com.example.dpadplayer.MediaStoreScanner
import com.example.dpadplayer.R
import com.google.android.exoplayer2.C
import com.google.android.exoplayer2.ExoPlayer
import com.google.android.exoplayer2.MediaItem
import com.google.android.exoplayer2.Player
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import androidx.collection.LruCache

class PlaybackService : Service() {

    companion object {
        const val COMMAND_PLAY        = "com.shomer.music.action.PLAY"
        const val COMMAND_PAUSE       = "com.shomer.music.action.PAUSE"
        const val COMMAND_NEXT        = "com.shomer.music.action.NEXT"
        const val COMMAND_PREV        = "com.shomer.music.action.PREV"
        const val COMMAND_SEEK_FWD    = "com.shomer.music.action.SEEK_FWD"
        const val COMMAND_SEEK_BWD    = "com.shomer.music.action.SEEK_BWD"
        const val COMMAND_SEEK_TO     = "com.shomer.music.action.SEEK_TO"
        const val COMMAND_PLAY_INDEX  = "com.shomer.music.action.PLAY_INDEX"
        const val COMMAND_PLAY_TRACK_ID = "com.shomer.music.action.PLAY_TRACK_ID"
        const val COMMAND_STOP        = "com.shomer.music.action.STOP"
        const val EXTRA_INDEX         = "index"
        const val EXTRA_POSITION      = "position"
        const val EXTRA_TRACK_ID      = "track_id"

        const val REPEAT_OFF = 0
        const val REPEAT_ALL = 1
        const val REPEAT_ONE = 2

        const val NOTIF_CHANNEL_ID = "dpad_player_channel"
        const val NOTIF_ID = 1
        private const val PREF_KEEP_SERVICE_WHEN_PAUSED = "keep_service_when_paused"
        private const val PREF_AUDIO_FOCUS_PAUSE_ON_DUCK = "audio_focus_pause_on_duck"

        private const val REQ_OPEN_APP = 100
        private const val REQ_PREV = 101
        private const val REQ_PLAY = 102
        private const val REQ_PAUSE = 103
        private const val REQ_NEXT = 104
        private const val REQ_STOP = 105

        private const val METADATA_NOTIFICATION_DEBOUNCE_MS = 300L
        private const val NOTIFICATION_PROGRESS_UPDATE_MS = 1000L
        private const val DUCK_VOLUME = 0.2f
        private const val NORMAL_VOLUME = 1.0f

        private val MEDIA_SESSION_ACTIONS =
            PlaybackStateCompat.ACTION_PLAY or
            PlaybackStateCompat.ACTION_PAUSE or
            PlaybackStateCompat.ACTION_PLAY_PAUSE or
            PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
            PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
            PlaybackStateCompat.ACTION_STOP or
            PlaybackStateCompat.ACTION_SEEK_TO
    }

    inner class LocalBinder : Binder() {
        fun getService(): PlaybackService = this@PlaybackService
    }
    private val binder = LocalBinder()

    private lateinit var player: ExoPlayer
    private lateinit var mediaSession: MediaSessionCompat
    private lateinit var audioManager: AudioManager
    private var audioFocusRequest: AudioFocusRequest? = null
    private var focusListener: AudioManager.OnAudioFocusChangeListener? = null
    private var focusAvailable = false
    private var unrecordedPlay: Track? = null
    private val catalogScanGate = Mutex()
    private var catalogPlayRequest = 0L
    private var catalogPlayJob: Job? = null
    private var isStoppingService = false
    private var pausedForTransientFocusLoss = false
    private var wasDucked = false
    private var lastNotificationProgressUpdateAt = 0L
    private var cachedArtUri: String? = null
    private var cachedArtBitmap: Bitmap? = null
    private val albumArtCache = object : LruCache<String, Bitmap>(4 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.allocationByteCount + 1023) / 1024
    }
    private var sleepTimerRunnable: Runnable? = null
    private var sleepTimerEndAtMs: Long = -1L
    private var lastSleepRemainingBucket: Long = Long.MIN_VALUE

    val tracks = mutableListOf<Track>()
    var currentIndex = 0
        private set

    // Shuffle / repeat state
    var shuffleOn  = false
    var repeatMode = REPEAT_OFF  // 0=off, 1=all, 2=one
    // Shuffled play order (indices into tracks)
    private val shuffleOrder = mutableListOf<Int>()
    private var shufflePos   = 0  // position within shuffleOrder

    // One activity owns the current UI callbacks; old teardown must not clear a replacement.
    internal var uiCallbackOwner: Any? = null

    // Callbacks for bound UI
    var onTrackChanged: ((Int) -> Unit)? = null
    var onPlaybackStateChanged: ((Boolean) -> Unit)? = null
    var onPositionChanged: ((Long) -> Unit)? = null
    var onShuffleChanged: ((Boolean) -> Unit)? = null
    var onRepeatChanged: ((Int) -> Unit)? = null
    var onQueueChanged: ((List<Track>) -> Unit)? = null
    var onSleepTimerChanged: ((Long) -> Unit)? = null

    // Seek-bar position polling
    private val mainHandler = Handler(Looper.getMainLooper())
    private val positionRunnable: Runnable = object : Runnable {
        override fun run() {
            onPositionChanged?.invoke(player.currentPosition)
            emitSleepTimerRemainingIfNeeded()
            val now = SystemClock.elapsedRealtime()
            if (player.isPlaying && now - lastNotificationProgressUpdateAt >= NOTIFICATION_PROGRESS_UPDATE_MS) {
                lastNotificationProgressUpdateAt = now
                updateNotification()
            }
            mainHandler.postDelayed(this, 500)
        }
    }
    private val metadataNotificationRunnable = Runnable {
        if (!isStoppingService) {
            updateNotification()
        }
    }

    // ─── Lifecycle ────────────────────────────────────────────────────────────

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        player = ExoPlayer.Builder(this)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        // Coroutine scope for background work tied to Service lifecycle
        serviceScope = CoroutineScope(Dispatchers.Main + Job())

        mediaSession = MediaSessionCompat(this, "dpad_player").apply {
            setFlags(MediaSessionCompat.FLAG_HANDLES_TRANSPORT_CONTROLS or
                     MediaSessionCompat.FLAG_HANDLES_MEDIA_BUTTONS)
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay()              { requestAudioFocusAndPlay() }
                override fun onPause()             { pausePlayback() }
                override fun onSkipToNext()        { next() }
                override fun onSkipToPrevious()    { prev() }
                override fun onStop()              { requestServiceStop(removeNotification = true) }
                override fun onSeekTo(pos: Long)   { this@PlaybackService.seekTo(pos) }
            })
            isActive = true
        }

        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                android.util.Log.d("PlaybackSvc", "onIsPlayingChanged isPlaying=$isPlaying")
                updatePlaybackState()
                if (isPlaying) {
                    val started = unrecordedPlay
                    if (started != null && player.currentMediaItem?.mediaId == started.uri.toString()) {
                        unrecordedPlay = null
                        recordPlayStat(started.id)
                    }
                    tryStartForeground()
                    startPositionPolling()
                } else {
                    // When playback stops, decide whether the service should remain
                    // around (to show the notification and allow resume) or shut
                    // down entirely to avoid wasted background work and battery.
                    stopPositionPolling()
                    // Give the UI the exact paused position without keeping a polling loop alive.
                    onPositionChanged?.invoke(player.currentPosition)
                    if (!isTransitioning && !player.playWhenReady && catalogPlayJob == null && shouldStopServiceWhenIdle()) {
                        // Remove the notification and stop the service so it no longer
                        // appears in the status bar and doesn't keep the process alive.
                        requestServiceStop(removeNotification = true)
                    } else {
                        if (!isTransitioning && !player.playWhenReady && catalogPlayJob == null && !keepServiceWhenPaused()) {
                            requestServiceStop(removeNotification = true)
                            return
                        }
                        // Keep the notification in the foreground to prevent the system
                        // from killing the service while paused.
                        tryStartForeground()
                    }
                }
                onPlaybackStateChanged?.invoke(isPlaying)
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED && catalogPlayJob == null) next()
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int
            ) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK ||
                    reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT) {
                    // A seek can be adjusted asynchronously by the decoder. Publish its
                    // real resulting position even when playback is paused.
                    updatePlaybackState()
                    onPositionChanged?.invoke(player.currentPosition)
                }
            }
        })

        // Tracks are pushed in by MainActivity after binding; nothing to load here.
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        android.util.Log.d("PlaybackSvc", "onStartCommand action=${intent?.action} flags=$flags")
        // Must call startForeground() immediately for any startForegroundService() request,
        // regardless of playback state, to avoid RemoteServiceException.
        tryStartForeground()
        MediaButtonReceiver.handleIntent(mediaSession, intent)
        when (intent?.action) {
            COMMAND_PLAY       -> requestAudioFocusAndPlay()
            COMMAND_PAUSE      -> pausePlayback()
            COMMAND_NEXT       -> next()
            COMMAND_PREV       -> prev()
            COMMAND_SEEK_FWD   -> seekBy(configuredSeekStepMs())
            COMMAND_SEEK_BWD   -> seekBy(-configuredSeekStepMs())
            COMMAND_SEEK_TO    -> seekTo(intent.getLongExtra(EXTRA_POSITION, 0))
            COMMAND_STOP       -> {
                pausePlayback()
                requestServiceStop(removeNotification = true)
                return START_NOT_STICKY
            }
            COMMAND_PLAY_INDEX -> {
                val idx = intent.getIntExtra(EXTRA_INDEX, 0)
                prepareAndPlay(idx)
            }
            COMMAND_PLAY_TRACK_ID -> {
                val trackId = intent.getLongExtra(EXTRA_TRACK_ID, -1L)
                if (trackId > 0L) playTrackById(trackId)
            }
        }
        return START_STICKY
    }

    private fun configuredSeekStepMs(): Long {
        val prefs = PreferenceManager.getDefaultSharedPreferences(this)
        return prefs.getString("seek_step", "15000")?.toLongOrNull() ?: 15_000L
    }

    private fun keepServiceWhenPaused(): Boolean {
        val prefs = PreferenceManager.getDefaultSharedPreferences(this)
        return prefs.getBoolean(PREF_KEEP_SERVICE_WHEN_PAUSED, true)
    }

    private fun seekBy(deltaMs: Long) {
        val duration = player.duration.takeIf { it >= 0 } ?: Long.MAX_VALUE
        val target = (player.currentPosition + deltaMs).coerceIn(0L, duration)
        seekTo(target)
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        android.util.Log.d("PlaybackSvc", "onDestroy — player released")
        stopPositionPolling()
        mainHandler.removeCallbacks(metadataNotificationRunnable)
        currentEnrichmentJob?.cancel()

        cachedArtBitmap = null
        cachedArtUri = null
        albumArtCache.evictAll()
        cancelSleepTimer()
        // Cancel background work
        cancelCatalogPlay()
        serviceScope.cancel()
        abandonAudioFocus()
        mediaSession.isActive = false
        mediaSession.release()
        player.release()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    // ─── Playback control ─────────────────────────────────────────────────────

    fun prepareAndPlay(index: Int) {
        if (index < 0 || index >= tracks.size || isStoppingService) { isTransitioning = false; return }
        cancelCatalogPlay()
        isTransitioning = true
        currentIndex = index
        if (shuffleOn) alignShuffleCursor()
        pausedForTransientFocusLoss = false
        player.playWhenReady = false
        val selected = tracks[index]
        unrecordedPlay = selected
        player.clearMediaItems()
        player.setMediaItem(MediaItem.Builder().setMediaId(selected.uri.toString()).setUri(selected.uri).build())
        player.prepare()

        // Request audio focus before playing
        val gainedFocus = requestAudioFocus()
        if (gainedFocus) {
            player.play()
        }

        // Cancel any pending per-track enrichment for previous items
        currentEnrichmentJob?.cancel()
        // Launch a coroutine to lazily load embedded artwork and basic tags
        val ctx = applicationContext
        val t = tracks[index]
        currentEnrichmentJob = serviceScope.launch {
            // Run IO-bound work on IO dispatcher
            val enriched = withContext(Dispatchers.IO) {
                MediaStoreScanner.enrichTrack(ctx, t)
            }
            // If enrichment provided new album art or updated metadata, apply it
            ensureActive()
            if (replaceOwnedQueueEntries(tracks, t, enriched)) {
                val active = currentIndex
                if (tracks.getOrNull(active) === enriched) {
                    onTrackChanged?.invoke(active)
                    if (player.isPlaying) updateMetadata(active)
                }
                notifyQueueChanged()
            }
        }

        updateMetadata(index)
        updatePlaybackState()
        onTrackChanged?.invoke(index)
        isTransitioning = false
    }

    private fun cancelCatalogPlay() {
        catalogPlayRequest++
        catalogPlayJob?.cancel()
        catalogPlayJob = null
    }

    private fun playTrackById(trackId: Long) {
        if (trackId <= 0L || isStoppingService) return
        cancelCatalogPlay()
        val request = catalogPlayRequest
        catalogPlayJob = serviceScope.launch {
            try {
                // A numeric library ID can be ambiguous across removable storage volumes.
                val all = catalogScanGate.withLock {
                    withContext(Dispatchers.IO) {
                        MediaStoreScanner.loadTracks(applicationContext, "title", requireAllVolumes = true)
                    }
                }
                if (request != catalogPlayRequest || isStoppingService) return@launch
                val match = all.singleOrNull { it.id == trackId } ?: return@launch
                val existingIndex = tracks.indexOfFirst { it.uri == match.uri }
                // Clear ownership before the common player action cancels older catalog work.
                catalogPlayJob = null
                if (existingIndex >= 0) prepareAndPlay(existingIndex)
                else playTracks(all, all.indexOf(match))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                // Unavailable provider/catalog: leave the user's live playback and queue untouched.
            } finally {
                if (request == catalogPlayRequest) catalogPlayJob = null
            }
        }
    }

    private fun handleAudioFocusChange(focus: Int) {
        when (focus) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                focusAvailable = false
                pausedForTransientFocusLoss = false
                if (player.playWhenReady) pausePlayback(releaseAudioFocus = false)
                abandonAudioFocus()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                focusAvailable = false
                if (player.playWhenReady) {
                    pausedForTransientFocusLoss = true
                    pausePlayback(releaseAudioFocus = false)
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                if (pauseWhenDucked()) {
                    focusAvailable = false
                    if (player.playWhenReady) {
                        pausedForTransientFocusLoss = true
                        pausePlayback(releaseAudioFocus = false)
                    }
                } else if (player.playWhenReady) {
                    player.volume = DUCK_VOLUME
                    wasDucked = true
                }
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                focusAvailable = true
                if (wasDucked) {
                    player.volume = NORMAL_VOLUME
                    wasDucked = false
                }
                val resume = pausedForTransientFocusLoss
                pausedForTransientFocusLoss = false
                if (resume && !isStoppingService && player.currentMediaItem != null) player.play()
            }
        }
    }

    private fun requestAudioFocus(): Boolean {
        if (isStoppingService) return false
        if (focusListener != null) return focusAvailable
        lateinit var listener: AudioManager.OnAudioFocusChangeListener
        listener = AudioManager.OnAudioFocusChangeListener { focus ->
            mainHandler.post {
                if (focusListener === listener && !isStoppingService) handleAudioFocusChange(focus)
            }
        }
        focusListener = listener
        val granted = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build())
                    .setWillPauseWhenDucked(pauseWhenDucked())
                    .setOnAudioFocusChangeListener(listener, mainHandler)
                    .build()
                audioFocusRequest = request
                audioManager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            } else {
                @Suppress("DEPRECATION")
                audioManager.requestAudioFocus(listener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN) ==
                        AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            }
        } catch (_: RuntimeException) {
            false
        }
        if (granted) focusAvailable = true
        else abandonAudioFocus()
        return granted
    }

    private fun requestAudioFocusAndPlay() {
        cancelCatalogPlay()
        if (currentIndex !in tracks.indices || isStoppingService) return
        if (player.currentMediaItem == null || player.playbackState == Player.STATE_IDLE) {
            prepareAndPlay(currentIndex)
        } else if (requestAudioFocus()) {
            pausedForTransientFocusLoss = false
            player.play()
        }
    }

    fun togglePlayback() {
        if (isStoppingService) return
        // isPlaying is false while buffering or temporarily paused by audio focus.
        // A local toggle must still be able to cancel that pending playback.
        if (player.playWhenReady || pausedForTransientFocusLoss || catalogPlayJob != null) {
            pausePlayback()
        } else {
            requestAudioFocusAndPlay()
        }
    }

    private fun pausePlayback(releaseAudioFocus: Boolean = true) {
        player.pause()
        if (releaseAudioFocus) {
            cancelCatalogPlay()
            pausedForTransientFocusLoss = false
            abandonAudioFocus()
        }
    }

    private fun pauseWhenDucked(): Boolean {
        val prefs = PreferenceManager.getDefaultSharedPreferences(this)
        return prefs.getBoolean(PREF_AUDIO_FOCUS_PAUSE_ON_DUCK, true)
    }

    private fun abandonAudioFocus() {
        val listener = focusListener
        val request = audioFocusRequest
        focusListener = null
        audioFocusRequest = null
        focusAvailable = false
        pausedForTransientFocusLoss = false
        if (wasDucked) {
            player.volume = NORMAL_VOLUME
            wasDucked = false
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (request != null) audioManager.abandonAudioFocusRequest(request)
            } else if (listener != null) {
                @Suppress("DEPRECATION")
                audioManager.abandonAudioFocus(listener)
            }
        } catch (_: RuntimeException) {
            // Local ownership is already invalidated; late callbacks cannot resume playback.
        }
    }

    private fun notifyQueueChanged() {
        onQueueChanged?.invoke(tracks.toList())
    }

    fun playTracks(newTracks: List<Track>, startIndex: Int) {
        if (startIndex !in newTracks.indices || isStoppingService) return
        tracks.clear()
        tracks.addAll(newTracks)
        if (shuffleOn) buildShuffleOrder()
        prepareAndPlay(startIndex)
        notifyQueueChanged()

    }

    private var isTransitioning = false
    // Coroutine scope and jobs for background enrichment
    private lateinit var serviceScope: CoroutineScope
    private var currentEnrichmentJob: Job? = null


    fun next() {
        cancelCatalogPlay()
        if (isTransitioning) return
        isTransitioning = true
        if (tracks.isEmpty()) { isTransitioning = false; return }
        when {
            repeatMode == REPEAT_ONE -> {
                player.pause()
                player.seekTo(0)
                requestAudioFocusAndPlay()
                isTransitioning = false
                return
            }
            shuffleOn -> {
                alignShuffleCursor()
                shufflePos = (shufflePos + 1) % shuffleOrder.size
                prepareAndPlay(shuffleOrder[shufflePos])
            }
            repeatMode == REPEAT_ALL -> prepareAndPlay((currentIndex + 1) % tracks.size)
            currentIndex < tracks.size - 1 -> prepareAndPlay(currentIndex + 1)
            else -> {
                pausePlayback()
                player.seekTo(0)
                isTransitioning = false
                if (!keepServiceWhenPaused()) requestServiceStop(removeNotification = true)
                else updatePlaybackState()
            }
        }
    }

    fun prev() {
        cancelCatalogPlay()
        if (isTransitioning) return
        isTransitioning = true
        if (tracks.isEmpty()) { isTransitioning = false; return }
        if (player.currentPosition > 3_000) {
            player.seekTo(0); updatePlaybackState(); isTransitioning = false; return
        }
        when {
            shuffleOn -> {
                alignShuffleCursor()
                shufflePos = ((shufflePos - 1) + shuffleOrder.size) % shuffleOrder.size
                prepareAndPlay(shuffleOrder[shufflePos])
            }
            else -> prepareAndPlay(if (currentIndex - 1 < 0) tracks.size - 1 else currentIndex - 1)
        }
    }

    fun toggleShuffle() {
        shuffleOn = !shuffleOn
        if (shuffleOn) buildShuffleOrder()
        onShuffleChanged?.invoke(shuffleOn)
    }

    fun playNextTrack(track: Track) {
        cancelCatalogPlay()
        if (tracks.isEmpty()) {
            tracks.add(track)
            prepareAndPlay(0)
            notifyQueueChanged()
            return
        }
        if (shuffleOn) alignShuffleCursor()
        val insertIndex = currentIndex + 1
        tracks.add(insertIndex, track)
        if (shuffleOn) {
            shuffleOrder.add(shufflePos + 1, insertIndex)
            for (i in 0 until shuffleOrder.size) {
                if (i != (shufflePos + 1) && shuffleOrder[i] >= insertIndex) {
                    shuffleOrder[i]++
                }
            }
        }
        notifyQueueChanged()
    }

    fun enqueueTrack(track: Track) {
        cancelCatalogPlay()
        if (tracks.isEmpty()) {
            tracks.add(track)
            prepareAndPlay(0)
            notifyQueueChanged()
            return
        }
        if (shuffleOn) alignShuffleCursor()
        tracks.add(track)
        if (shuffleOn) {
            shuffleOrder.add(tracks.size - 1)
        }
        notifyQueueChanged()

    }

    fun cycleRepeat() {
        repeatMode = (repeatMode + 1) % 3
        onRepeatChanged?.invoke(repeatMode)
    }

    private fun alignShuffleCursor() {
        // Direct queue selections and initial library seeding can bypass shuffled navigation.
        if (shuffleOrder.size != tracks.size) {
            buildShuffleOrder()
        } else if (shuffleOrder.getOrNull(shufflePos) != currentIndex) {
            val position = shuffleOrder.indexOf(currentIndex)
            if (position >= 0) shufflePos = position else buildShuffleOrder()
        }
    }

    private fun buildShuffleOrder() {
        shuffleOrder.clear()
        shuffleOrder.addAll((tracks.indices).toMutableList().also { it.shuffle() })
        shufflePos = shuffleOrder.indexOf(currentIndex).coerceAtLeast(0)
    }

    fun seekTo(positionMs: Long) {
        val duration = player.duration.takeIf { it >= 0 } ?: Long.MAX_VALUE
        player.seekTo(positionMs.coerceIn(0L, duration))
        updatePlaybackState()
        // ExoPlayer exposes the masked seek position immediately. A discontinuity
        // listener above also publishes any decoder-adjusted position. Paused users
        // must not have to resume playback to see where the D-pad moved them.
        onPositionChanged?.invoke(player.currentPosition)
    }

    // Decide whether the service should stop when playback is not active.
    // We stop the service when there's no queue (tracks empty) or when the
    // player is idle/ended and user hasn't left a paused session to resume.
    private fun shouldStopServiceWhenIdle(): Boolean {
        // During track transitions the player briefly enters STATE_IDLE — don't stop.
        if (isTransitioning) return false
        // If there are no tracks queued, nothing to show — stop the service.
        if (tracks.isEmpty()) return true
        // If player is in an ended or idle state and not playing, stop.
        val state = player.playbackState
        if (!player.isPlaying && (state == Player.STATE_IDLE || state == Player.STATE_ENDED)) return true
        // Otherwise keep the service alive so the user can resume playback.
        return false
    }

    private fun requestServiceStop(removeNotification: Boolean) {
        if (isStoppingService) return
        android.util.Log.d("PlaybackSvc", "requestServiceStop removeNotification=$removeNotification")
        isStoppingService = true
        cancelCatalogPlay()
        stopPositionPolling()
        mainHandler.removeCallbacks(metadataNotificationRunnable)
        currentEnrichmentJob?.cancel()

        cachedArtBitmap = null
        cachedArtUri = null
        albumArtCache.evictAll()
        abandonAudioFocus()
        if (removeNotification) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } else {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
        }
        stopSelf()
    }

    val isPlaying get() = player.isPlaying
    val currentPosition get() = player.currentPosition
    val duration get() = if (currentIndex in tracks.indices) tracks[currentIndex].duration else 0L
    val audioSessionId get() = player.audioSessionId

    fun setPlaybackSpeed(speed: Float) {
        val value = speed.coerceIn(0.5f, 2.0f)
        player.setPlaybackSpeed(value)
        updatePlaybackState()
    }

    fun getPlaybackSpeed(): Float = player.playbackParameters.speed

    fun startSleepTimer(durationMs: Long) {
        cancelSleepTimer()
        if (durationMs <= 0L) return
        sleepTimerEndAtMs = SystemClock.elapsedRealtime() + durationMs
        lastSleepRemainingBucket = Long.MIN_VALUE
        onSleepTimerChanged?.invoke(durationMs)
        sleepTimerRunnable = Runnable {
            pausePlayback()
            sleepTimerEndAtMs = -1L
            lastSleepRemainingBucket = Long.MIN_VALUE
            onSleepTimerChanged?.invoke(-1L)
            requestServiceStop(removeNotification = true)
        }.also { runnable ->
            mainHandler.postDelayed(runnable, durationMs)
        }
    }

    fun cancelSleepTimer() {
        sleepTimerRunnable?.let { mainHandler.removeCallbacks(it) }
        sleepTimerRunnable = null
        sleepTimerEndAtMs = -1L
        lastSleepRemainingBucket = Long.MIN_VALUE
        onSleepTimerChanged?.invoke(-1L)
    }

    fun sleepTimerRemainingMs(): Long {
        if (sleepTimerEndAtMs <= 0L) return -1L
        return (sleepTimerEndAtMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
    }

    // ─── MediaSession state ───────────────────────────────────────────────────

    private fun updatePlaybackState() {
        val state = if (player.isPlaying) PlaybackStateCompat.STATE_PLAYING
                    else PlaybackStateCompat.STATE_PAUSED
        mediaSession.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(MEDIA_SESSION_ACTIONS)
                .setState(state, player.currentPosition, player.playbackParameters.speed)
                .build()
        )
    }

    private fun updateMetadata(index: Int) {
        if (index < 0 || index >= tracks.size) return
        val t = tracks[index]
        val artBitmap = loadAlbumArtBitmap(t.albumArtUri)
        val builder = MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE,  t.title)
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, t.artist)
            .putString(MediaMetadataCompat.METADATA_KEY_ALBUM,  t.album)
            .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, t.duration)
            .putString(MediaMetadataCompat.METADATA_KEY_ALBUM_ART_URI, t.albumArtUri.toString())
        if (artBitmap != null) {
            // Embedding the bitmap drives the lock screen album art card directly
            builder.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, artBitmap)
        }
        mediaSession.setMetadata(builder.build())
        scheduleNotificationRefreshFromMetadata()
    }

    private fun scheduleNotificationRefreshFromMetadata() {
        if (isStoppingService) return
        mainHandler.removeCallbacks(metadataNotificationRunnable)
        mainHandler.postDelayed(metadataNotificationRunnable, METADATA_NOTIFICATION_DEBOUNCE_MS)
    }

    // Decode album art from a URI into a Bitmap suitable for the notification and lock screen.
    // Returns null gracefully if the URI is empty, null, or unreadable.
    private fun loadAlbumArtBitmap(uri: Uri?): Bitmap? {
        if (uri == null || uri == Uri.EMPTY) return null
        val key = uri.toString()
        albumArtCache.get(key)?.let { return it }
        if (cachedArtUri == key && cachedArtBitmap != null) {
            return cachedArtBitmap
        }
        return try {
            // Notification artwork must not decode a source-sized bitmap on the service thread;
            // 256 px is plenty for the notification and lock screen on a 240x320 screen.
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, bounds)
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            val largestSide = maxOf(bounds.outWidth, bounds.outHeight)
            while ((largestSide - 1) / sample >= 256) sample *= 2
            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, options)?.also { decoded ->
                    cachedArtUri = key
                    cachedArtBitmap = decoded
                    albumArtCache.put(key, decoded)
                }
            }
        } catch (_: Exception) {
            if (cachedArtUri == key) {
                cachedArtUri = null
                cachedArtBitmap = null
            }
            null
        }
    }

    fun moveQueueItem(
        from: Int, to: Int, source: Track, destination: Track, onAccepted: () -> Unit
    ): Boolean {
        if (isStoppingService || from == to ||
            tracks.getOrNull(from) !== source || tracks.getOrNull(to) !== destination
        ) return false
        cancelCatalogPlay()
        val moved = tracks.removeAt(from)
        tracks.add(to, moved)

        currentIndex = when {
            currentIndex == from -> to
            from < currentIndex && to >= currentIndex -> currentIndex - 1
            from > currentIndex && to <= currentIndex -> currentIndex + 1
            else -> currentIndex
        }

        if (shuffleOn) {
            buildShuffleOrder()
        }
        // Notify the initiating adapter of the exact move before publishing the full snapshot.
        // ItemTouchHelper needs notifyItemMoved while handling its onMove callback.
        onAccepted()
        onTrackChanged?.invoke(currentIndex)
        notifyQueueChanged()
        return true
    }

    // ─── Notification ─────────────────────────────────────────────────────────

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                NOTIF_CHANNEL_ID, "DPAD Music",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                setShowBadge(false)
                enableLights(false)
                enableVibration(false)
            }
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(ch)
        }
    }

    private fun buildNotification(): android.app.Notification {
        createNotificationChannel()
        val t = if (currentIndex in tracks.indices) tracks[currentIndex] else null

        // Tapping the notification opens the app
        val openIntent = PendingIntent.getActivity(
            this, REQ_OPEN_APP, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val prevPendingIntent = PendingIntent.getService(
            this,
            REQ_PREV,
            Intent(this, PlaybackService::class.java).setAction(COMMAND_PREV),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val playPendingIntent = PendingIntent.getService(
            this,
            REQ_PLAY,
            Intent(this, PlaybackService::class.java).setAction(COMMAND_PLAY),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val pausePendingIntent = PendingIntent.getService(
            this,
            REQ_PAUSE,
            Intent(this, PlaybackService::class.java).setAction(COMMAND_PAUSE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val nextPendingIntent = PendingIntent.getService(
            this,
            REQ_NEXT,
            Intent(this, PlaybackService::class.java).setAction(COMMAND_NEXT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        // Stop / dismiss action — sends COMMAND_STOP which pauses and calls stopSelf()
        val stopPendingIntent = PendingIntent.getService(
            this, REQ_STOP,
            Intent(this, PlaybackService::class.java).setAction(COMMAND_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val prevAction = NotificationCompat.Action.Builder(
            R.drawable.ic_skip_previous, getString(R.string.notification_action_previous),
            prevPendingIntent
        ).build()

        val playPauseAction = if (player.isPlaying) {
            NotificationCompat.Action.Builder(
                R.drawable.ic_pause, getString(R.string.notification_action_pause),
                pausePendingIntent
            ).build()
        } else {
            NotificationCompat.Action.Builder(
                R.drawable.ic_play, getString(R.string.notification_action_play),
                playPendingIntent
            ).build()
        }

        val nextAction = NotificationCompat.Action.Builder(
            R.drawable.ic_skip_next, getString(R.string.notification_action_next),
            nextPendingIntent
        ).build()

        val stopAction = NotificationCompat.Action.Builder(
            R.drawable.ic_stop, getString(R.string.notification_action_stop),
            stopPendingIntent
        ).build()

        // Load album art bitmap for the large icon (notification) and lock screen
        val artBitmap = t?.albumArtUri?.let { loadAlbumArtBitmap(it) }

        val builder = NotificationCompat.Builder(this, NOTIF_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_music_note)
            .setContentTitle(t?.title ?: getString(R.string.app_name))
            .setContentText(t?.let { "${it.artist} — ${it.album}" } ?: "")
            .setContentIntent(openIntent)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setSilent(true)
            .setShowWhen(false)
            .setOngoing(player.isPlaying)
            .addAction(prevAction)        // index 0
            .addAction(playPauseAction)   // index 1
            .addAction(nextAction)        // index 2
            .addAction(stopAction)        // index 3
            .setStyle(
                MediaStyle()
                    .setMediaSession(mediaSession.sessionToken)
                    // Show prev, play/pause, next in the collapsed single-line view
                    .setShowActionsInCompactView(0, 1, 2)
                    // Show the cancel/stop button so swiping expanded shows it
                    .setShowCancelButton(true)
                    .setCancelButtonIntent(stopPendingIntent)
            )

        // Album art as large icon in the notification shade
        if (artBitmap != null) {
            builder.setLargeIcon(artBitmap)
        }

        // Seekbar: on Android 13+ (API 33) NotificationCompat supports progress natively
        // through MediaStyle + MediaSession; the system reads position from PlaybackState.
        // For pre-33 we set a determinate progress bar as a fallback.
        val duration = t?.duration ?: 0L
        val position = player.currentPosition
        if (duration > 0) {
            builder.setProgress(duration.toInt().coerceAtLeast(1), position.toInt().coerceIn(0, duration.toInt()), false)
        }

        return builder.build()
    }

    private fun tryStartForeground() {
        try {
            android.util.Log.d("PlaybackSvc", "tryStartForeground calling startForeground")
            startForeground(NOTIF_ID, buildNotification())
            android.util.Log.d("PlaybackSvc", "tryStartForeground succeeded")
        } catch (e: Exception) {
            android.util.Log.e("PlaybackSvc", "tryStartForeground FAILED", e)
        }
    }

    private fun updateNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification())
    }

    private fun recordPlayStat(trackId: Long) {
        serviceScope.launch(Dispatchers.IO) {
            try {
                val db = com.example.dpadplayer.db.AppDatabase.getInstance(applicationContext)
                db.playStatsDao().recordPlay(trackId, System.currentTimeMillis())
            } catch (_: Exception) { }
        }
    }

    private fun emitSleepTimerRemainingIfNeeded() {
        val remaining = sleepTimerRemainingMs()
        val bucket = if (remaining < 0L) -1L else (remaining / 1000L)
        if (bucket != lastSleepRemainingBucket) {
            lastSleepRemainingBucket = bucket
            onSleepTimerChanged?.invoke(remaining)
        }
    }

    // ─── Position polling ─────────────────────────────────────────────────────

    private fun startPositionPolling() {
        stopPositionPolling()
        mainHandler.post(positionRunnable)
    }

    private fun stopPositionPolling() {
        mainHandler.removeCallbacks(positionRunnable)
    }
}
