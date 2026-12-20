package com.example.dpadplayer.playback

import android.Manifest
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.Process
import android.net.Uri
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.MediaDescriptionCompat
import android.support.v4.media.session.MediaSessionCompat
import androidx.core.content.ContextCompat
import androidx.media.MediaBrowserServiceCompat
import androidx.media.MediaSessionManager
import androidx.preference.PreferenceManager
import com.example.dpadplayer.MediaStoreScanner
import com.example.dpadplayer.MusicLibrary
import com.example.dpadplayer.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class DPadMediaBrowserService : MediaBrowserServiceCompat() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var mediaSession: MediaSessionCompat? = null
    private val handler = Handler(Looper.getMainLooper())
    private val scanGate = Mutex()
    private var cachedLibrary: MusicLibrary.Library? = null
    private var cachedAt = 0L
    private var cacheEpoch = 0L
    private var closing = false
    private data class PendingBrowse(val timeout: Runnable, var job: Job? = null)
    private val pending = mutableMapOf<Result<MutableList<MediaBrowserCompat.MediaItem>>, PendingBrowse>()
    private val prefs by lazy { PreferenceManager.getDefaultSharedPreferences(this) }
    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == PREF_EXTERNAL_CATALOG) {
            invalidateCatalog()
            pending.keys.toList().forEach { finishBrowse(it, mutableListOf()) }
            notifyChildrenChanged(MediaBrowsePolicy.ROOT_ID)
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs.registerOnSharedPreferenceChangeListener(preferenceListener)
        mediaSession = MediaSessionCompat(this, "dpad_browser_session").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() {
                    startPlaybackServiceCommand(PlaybackService.COMMAND_PLAY)
                }

                override fun onPause() {
                    startPlaybackServiceCommand(PlaybackService.COMMAND_PAUSE)
                }

                override fun onSkipToNext() {
                    startPlaybackServiceCommand(PlaybackService.COMMAND_NEXT)
                }

                override fun onSkipToPrevious() {
                    startPlaybackServiceCommand(PlaybackService.COMMAND_PREV)
                }

                override fun onPlayFromMediaId(mediaId: String?, extras: Bundle?) {
                    if (!canBrowseCatalog(currentController()) || !hasAudioPermission()) return
                    val trackId = MediaBrowsePolicy.playableTrackId(mediaId) ?: return
                    startPlaybackServiceCommand(
                        PlaybackService.COMMAND_PLAY_TRACK_ID,
                        Bundle().apply { putLong(PlaybackService.EXTRA_TRACK_ID, trackId) }
                    )
                }
            })
            isActive = true
        }
        sessionToken = mediaSession?.sessionToken
    }

    override fun onDestroy() {
        closing = true
        prefs.unregisterOnSharedPreferenceChangeListener(preferenceListener)
        invalidateCatalog()
        pending.keys.toList().forEach { finishBrowse(it, mutableListOf()) }
        mediaSession?.release()
        mediaSession = null
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onGetRoot(
        clientPackageName: String,
        clientUid: Int,
        rootHints: Bundle?
    ): BrowserRoot {
        // Keep the media session discoverable. Library requests are authorized independently.
        return BrowserRoot(MediaBrowsePolicy.ROOT_ID, null)
    }

    override fun onLoadChildren(
        parentId: String,
        result: Result<MutableList<MediaBrowserCompat.MediaItem>>
    ) = loadChildren(parentId, result, null)

    override fun onLoadChildren(
        parentId: String,
        result: Result<MutableList<MediaBrowserCompat.MediaItem>>,
        options: Bundle,
    ) = loadChildren(parentId, result, options)

    private data class CatalogPage(val node: String, val offset: Long, val count: Int, val continuation: Boolean)

    private fun catalogPage(parentId: String, options: Bundle?): CatalogPage? {
        if (parentId.length > MAX_NODE_LENGTH + 24) return null
        if (parentId.startsWith(MORE_PREFIX)) {
            val split = parentId.indexOf(':', MORE_PREFIX.length)
            if (split < 0) return null
            val offset = parentId.substring(MORE_PREFIX.length, split).toIntOrNull() ?: return null
            val node = parentId.substring(split + 1)
            if (offset <= 0 || offset % LEGACY_PAGE_COUNT != 0 || node.length > MAX_NODE_LENGTH ||
                node == MediaBrowsePolicy.ROOT_ID || !MediaBrowsePolicy.isCatalogNode(node)) return null
            return CatalogPage(node, offset.toLong(), LEGACY_PAGE_COUNT, true)
        }
        if (parentId.length > MAX_NODE_LENGTH || !MediaBrowsePolicy.isCatalogNode(parentId)) return null
        val page = options?.getInt(MediaBrowserCompat.EXTRA_PAGE, -1) ?: -1
        val size = options?.getInt(MediaBrowserCompat.EXTRA_PAGE_SIZE, -1) ?: -1
        if (page == -1 && size == -1) return CatalogPage(parentId, 0, LEGACY_PAGE_COUNT, true)
        if (page < 0 || size !in 1..MAX_PAGE_COUNT) return null
        return CatalogPage(parentId, page.toLong() * size, size, false)
    }

    private fun loadChildren(
        parentId: String,
        result: Result<MutableList<MediaBrowserCompat.MediaItem>>,
        options: Bundle?,
    ) {
        val page = catalogPage(parentId, options)
        // The framework exposes the remote identity only during this callback, not in the coroutine.
        val browser = runCatching { currentBrowserInfo }.getOrNull()
        val hasRead = hasAudioPermission()
        if (!hasRead) invalidateCatalog()
        if (closing || !hasRead || !canBrowseCatalog(browser) || page == null) {
            result.sendResult(mutableListOf())
            return
        }
        if (page.node == MediaBrowsePolicy.ROOT_ID) {
            val ids = listOf(MediaBrowsePolicy.SONGS_ID, MediaBrowsePolicy.ALBUMS_ID, MediaBrowsePolicy.ARTISTS_ID)
            val labels = listOf(R.string.menu_songs, R.string.menu_albums, R.string.menu_artists)
            result.sendResult(pageItems(page, ids.indices.toList()) { index ->
                browsableItem(ids[index], getString(labels[index]))
            })
            return
        }
        if (pending.size >= MAX_PENDING_BROWSES) {
            result.sendResult(mutableListOf())
            return
        }
        result.detach()
        val epoch = cacheEpoch
        val query = PendingBrowse(Runnable { finishBrowse(result, mutableListOf()) })
        pending[result] = query
        handler.postDelayed(query.timeout, BROWSE_TIMEOUT_MS)
        query.job = serviceScope.launch {
            try {
                val items = buildChildren(page, epoch)
                val stillHasRead = hasAudioPermission()
                val allowed = !closing && stillHasRead && epoch == cacheEpoch && canBrowseCatalog(browser)
                if (!stillHasRead) invalidateCatalog()
                finishBrowse(result, if (allowed) items else mutableListOf())
            } catch (cancelled: CancellationException) {
                finishBrowse(result, mutableListOf())
                throw cancelled
            } catch (_: Exception) {
                // A detached request must finish even if the provider/cache fails.
                finishBrowse(result, mutableListOf())
            }
        }
    }

    private fun finishBrowse(
        result: Result<MutableList<MediaBrowserCompat.MediaItem>>,
        items: MutableList<MediaBrowserCompat.MediaItem>,
    ) {
        val query = pending.remove(result) ?: return
        handler.removeCallbacks(query.timeout)
        query.job?.cancel()
        // A disconnected remote client cannot be retried with stale catalog items.
        runCatching { result.sendResult(items) }
    }

    private fun hasAudioPermission(): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
            else Manifest.permission.READ_EXTERNAL_STORAGE
        return ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun invalidateCatalog() {
        cacheEpoch++
        cachedLibrary = null
        cachedAt = 0L
    }

    private fun currentController(): MediaSessionManager.RemoteUserInfo? =
        runCatching { mediaSession?.currentControllerInfo }.getOrNull()

    private fun canBrowseCatalog(client: MediaSessionManager.RemoteUserInfo?): Boolean {
        val trusted = client != null && (client.uid == Process.myUid() ||
            runCatching { MediaSessionManager.getSessionManager(this).isTrustedForMediaControl(client) }
                .getOrDefault(false))
        return MediaBrowsePolicy.canBrowseCatalog(trusted, prefs.getBoolean(PREF_EXTERNAL_CATALOG, false))
    }

    private suspend fun buildChildren(page: CatalogPage, epoch: Long): MutableList<MediaBrowserCompat.MediaItem> {
        val library = loadLibrary(epoch) ?: return mutableListOf()
        val node = page.node
        return when {
            node == MediaBrowsePolicy.SONGS_ID -> pageItems(page, library.tracks, ::playableTrackItem)

            node == MediaBrowsePolicy.ALBUMS_ID -> pageItems(page, library.albums) { album ->
                val id = "${MediaBrowsePolicy.ALBUM_ID}:${album.id}"
                if (id.length > MAX_NODE_LENGTH) null else browsableItem(
                    id, album.name, album.artist,
                    catalogArt(album.albumArtUri) ?: catalogArt(album.songs.firstOrNull()?.mediaStoreAlbumArtUri)
                )
            }

            node.startsWith("${MediaBrowsePolicy.ALBUM_ID}:") -> {
                val album = library.albums.firstOrNull { it.id == node.substringAfter(':') }
                pageItems(page, album?.songs.orEmpty(), ::playableTrackItem)
            }

            node == MediaBrowsePolicy.ARTISTS_ID -> pageItems(page, library.artists) { artist ->
                val id = "${MediaBrowsePolicy.ARTIST_ID}:${artist.id}"
                if (id.length > MAX_NODE_LENGTH) null else browsableItem(id, artist.name, "${artist.albumCount} albums")
            }

            node.startsWith("${MediaBrowsePolicy.ARTIST_ID}:") -> {
                val artist = library.artists.firstOrNull { it.id == node.substringAfter(':') }
                pageItems(page, artist?.songs.orEmpty(), ::playableTrackItem)
            }

            // The exported service still never queries local playlists or play statistics.
            else -> mutableListOf()
        }
    }

    private fun <T> pageItems(
        page: CatalogPage,
        all: List<T>,
        convert: (T) -> MediaBrowserCompat.MediaItem?,
    ): MutableList<MediaBrowserCompat.MediaItem> {
        if (page.offset >= all.size.toLong()) return mutableListOf()
        val start = page.offset.toInt()
        val end = minOf(page.offset + page.count, all.size.toLong()).toInt()
        val result = all.subList(start, end).mapNotNull(convert).toMutableList()
        if (page.continuation && end < all.size) {
            result.add(browsableItem("$MORE_PREFIX$end:${page.node}", getString(R.string.media_browser_more_items)))
        }
        return result
    }

    private suspend fun loadLibrary(epoch: Long): MusicLibrary.Library? = scanGate.withLock {
        if (closing || !hasAudioPermission() || epoch != cacheEpoch) return@withLock null
        val now = SystemClock.elapsedRealtime()
        cachedLibrary?.takeIf { now - cachedAt < CACHE_LIFETIME_MS }?.let { return@withLock it }
        val library = withContext(Dispatchers.IO) {
            MusicLibrary.build(MediaStoreScanner.loadTracks(applicationContext, "title"))
        }
        if (closing || !hasAudioPermission() || epoch != cacheEpoch) return@withLock null
        cachedLibrary = library
        cachedAt = SystemClock.elapsedRealtime()
        library
    }

    private fun startPlaybackServiceCommand(action: String, extras: Bundle? = null) {
        val intent = Intent(this, PlaybackService::class.java).setAction(action)
        if (extras != null) intent.putExtras(extras)
        startService(intent)
    }

    private fun browsableItem(
        id: String,
        title: String,
        subtitle: String? = null,
        icon: Uri? = null,
    ): MediaBrowserCompat.MediaItem {
        return MediaBrowserCompat.MediaItem(
            MediaDescriptionCompat.Builder()
                .setMediaId(id)
                .setTitle(title.take(MAX_LABEL_LENGTH))
                .setSubtitle(subtitle?.take(MAX_LABEL_LENGTH))
                .setIconUri(catalogArt(icon))
                .build(),
            MediaBrowserCompat.MediaItem.FLAG_BROWSABLE
        )
    }

    private fun playableTrackItem(track: Track): MediaBrowserCompat.MediaItem {
        return MediaBrowserCompat.MediaItem(
            MediaDescriptionCompat.Builder()
                .setMediaId("${MediaBrowsePolicy.ID_TRACK}:${track.id}")
                .setTitle(track.title.take(MAX_LABEL_LENGTH))
                .setSubtitle(track.artist.take(MAX_LABEL_LENGTH))
                .setDescription(track.album.take(MAX_LABEL_LENGTH))
                .setIconUri(catalogArt(track.albumArtUri) ?: catalogArt(track.mediaStoreAlbumArtUri))
                .build(),
            MediaBrowserCompat.MediaItem.FLAG_PLAYABLE
        )
    }

    /** Android may accept MediaStore artwork; do not expose local cache paths or file:// URIs. */
    private fun catalogArt(uri: Uri?): Uri? = uri?.takeIf {
        it.scheme == "content" && it.authority == "media" && it.toString().length <= 256
    }

    companion object {
        private const val PREF_EXTERNAL_CATALOG = "external_media_catalog"
        private const val MAX_PENDING_BROWSES = 12
        private const val BROWSE_TIMEOUT_MS = 10000L
        private const val CACHE_LIFETIME_MS = 30000L
        private const val MAX_PAGE_COUNT = 100
        private const val LEGACY_PAGE_COUNT = MAX_PAGE_COUNT - 1
        private const val MAX_NODE_LENGTH = 512
        private const val MAX_LABEL_LENGTH = 128
        private const val MORE_PREFIX = "more:"
    }
}
