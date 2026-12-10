package com.example.dpadplayer.playback

import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.os.Process
import android.net.Uri
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.MediaDescriptionCompat
import android.support.v4.media.session.MediaSessionCompat
import androidx.media.MediaBrowserServiceCompat
import androidx.media.MediaSessionManager
import androidx.preference.PreferenceManager
import com.example.dpadplayer.MediaStoreScanner
import com.example.dpadplayer.MusicLibrary
import com.example.dpadplayer.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DPadMediaBrowserService : MediaBrowserServiceCompat() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var mediaSession: MediaSessionCompat? = null
    private var cachedTracks: List<Track> = emptyList()
    private var cachedLibrary: MusicLibrary.Library? = null
    private val prefs by lazy { PreferenceManager.getDefaultSharedPreferences(this) }
    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == PREF_EXTERNAL_CATALOG) notifyChildrenChanged(MediaBrowsePolicy.ROOT_ID)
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
                    if (!canBrowseCatalog(currentController())) return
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
        prefs.unregisterOnSharedPreferenceChangeListener(preferenceListener)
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
    ) {
        // The framework exposes the remote identity only during this callback, not in the coroutine.
        val browser = runCatching { currentBrowserInfo }.getOrNull()
        if (!canBrowseCatalog(browser) || !MediaBrowsePolicy.isCatalogNode(parentId)) {
            result.sendResult(mutableListOf())
            return
        }
        if (parentId == MediaBrowsePolicy.ROOT_ID) {
            result.sendResult(mutableListOf(
                browsableItem(MediaBrowsePolicy.SONGS_ID, getString(R.string.menu_songs)),
                browsableItem(MediaBrowsePolicy.ALBUMS_ID, getString(R.string.menu_albums)),
                browsableItem(MediaBrowsePolicy.ARTISTS_ID, getString(R.string.menu_artists)),
            ))
            return
        }
        result.detach()
        serviceScope.launch {
            val items = try {
                buildChildren(parentId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: SecurityException) {
                // The app's music permission can be revoked while a browse request is running.
                mutableListOf()
            }
            // Do not return pending results if broader browsing was switched off in the meantime.
            result.sendResult(if (canBrowseCatalog(browser)) items else mutableListOf())
        }
    }

    private fun currentController(): MediaSessionManager.RemoteUserInfo? =
        runCatching { mediaSession?.currentControllerInfo }.getOrNull()

    private fun canBrowseCatalog(client: MediaSessionManager.RemoteUserInfo?): Boolean {
        val trusted = client != null && (client.uid == Process.myUid() ||
            runCatching { MediaSessionManager.getSessionManager(this).isTrustedForMediaControl(client) }
                .getOrDefault(false))
        return MediaBrowsePolicy.canBrowseCatalog(trusted, prefs.getBoolean(PREF_EXTERNAL_CATALOG, false))
    }

    private suspend fun buildChildren(parentId: String): MutableList<MediaBrowserCompat.MediaItem> {
        val library = loadLibrary()
        return when {
            parentId == MediaBrowsePolicy.SONGS_ID ->
                library.tracks.map { playableTrackItem(it) }.toMutableList()

            parentId == MediaBrowsePolicy.ALBUMS_ID -> library.albums.map { album ->
                browsableItem(
                    "${MediaBrowsePolicy.ALBUM_ID}:${album.id}",
                    album.name,
                    album.artist,
                    catalogArt(album.albumArtUri) ?: catalogArt(album.songs.firstOrNull()?.mediaStoreAlbumArtUri)
                )
            }.toMutableList()

            parentId.startsWith("${MediaBrowsePolicy.ALBUM_ID}:") -> {
                val key = parentId.substringAfter(':')
                val album = library.albums.firstOrNull { it.id == key }
                album?.songs?.map { playableTrackItem(it) }?.toMutableList() ?: mutableListOf()
            }

            parentId == MediaBrowsePolicy.ARTISTS_ID -> library.artists.map { artist ->
                browsableItem("${MediaBrowsePolicy.ARTIST_ID}:${artist.id}", artist.name, "${artist.albumCount} albums")
            }.toMutableList()

            parentId.startsWith("${MediaBrowsePolicy.ARTIST_ID}:") -> {
                val key = parentId.substringAfter(':')
                val artist = library.artists.firstOrNull { it.id == key }
                artist?.songs?.map { playableTrackItem(it) }?.toMutableList() ?: mutableListOf()
            }

            // This service never queries playlists or play statistics; those stay in the local app.
            else -> mutableListOf()
        }
    }

    private suspend fun loadLibrary(): MusicLibrary.Library {
        cachedLibrary?.let { return it }
        val tracks = loadTracksForBrowse()
        val library = MusicLibrary.build(tracks)
        cachedLibrary = library
        return library
    }

    private suspend fun loadTracksForBrowse(): List<Track> {
        if (cachedTracks.isNotEmpty()) return cachedTracks
        val loaded = withContext(Dispatchers.IO) {
            MediaStoreScanner.loadTracks(applicationContext, "title")
        }
        cachedTracks = loaded
        return loaded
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
                .setTitle(title)
                .setSubtitle(subtitle)
                .setIconUri(catalogArt(icon))
                .build(),
            MediaBrowserCompat.MediaItem.FLAG_BROWSABLE
        )
    }

    private fun playableTrackItem(track: Track): MediaBrowserCompat.MediaItem {
        return MediaBrowserCompat.MediaItem(
            MediaDescriptionCompat.Builder()
                .setMediaId("${MediaBrowsePolicy.ID_TRACK}:${track.id}")
                .setTitle(track.title)
                .setSubtitle(track.artist)
                .setDescription(track.album)
                .setIconUri(catalogArt(track.albumArtUri) ?: catalogArt(track.mediaStoreAlbumArtUri))
                .build(),
            MediaBrowserCompat.MediaItem.FLAG_PLAYABLE
        )
    }

    /** Android may accept MediaStore artwork; do not expose local cache paths or file:// URIs. */
    private fun catalogArt(uri: Uri?): Uri? = uri?.takeIf { it.scheme == "content" && it.authority == "media" }

    companion object {
        private const val PREF_EXTERNAL_CATALOG = "external_media_catalog"
    }
}
