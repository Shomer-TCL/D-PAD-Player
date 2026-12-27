package com.example.dpadplayer

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MediatorLiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.asLiveData
import androidx.lifecycle.viewModelScope
import com.example.dpadplayer.db.AppDatabase
import com.example.dpadplayer.db.PlaylistEntity
import com.example.dpadplayer.db.PlaylistSongEntity
import com.example.dpadplayer.db.PlayStatEntity
import com.example.dpadplayer.playback.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch


class MusicViewModel(app: Application) : AndroidViewModel(app) {
    var activeLibraryTab = -1
    var homeMenuFocusPos = 0
    private val libraryTabFocusPositions = IntArray(8) { -1 }

    fun getLibraryTabFocusPosition(tab: Int): Int =
        libraryTabFocusPositions.getOrElse(tab) { -1 }

    fun setLibraryTabFocusPosition(tab: Int, position: Int) {
        if (tab in libraryTabFocusPositions.indices) {
            libraryTabFocusPositions[tab] = position.coerceAtLeast(0)
        }
    }

    // ── Playback state ────────────────────────────────────────────────────────

    private val _tracks = MutableLiveData<List<Track>>(emptyList())
    val tracks: LiveData<List<Track>> = _tracks

    private val _currentIndex = MutableLiveData<Int>(-1)
    val currentIndex: LiveData<Int> = _currentIndex

    private val _isPlaying = MutableLiveData<Boolean>(false)
    val isPlaying: LiveData<Boolean> = _isPlaying

    private val _position = MutableLiveData<Long>(0L)
    val position: LiveData<Long> = _position

    private val _repeatMode = MutableLiveData<Int>(REPEAT_OFF)
    val repeatMode: LiveData<Int> = _repeatMode

    private val _shuffleOn = MutableLiveData<Boolean>(false)
    val shuffleOn: LiveData<Boolean> = _shuffleOn

    private val _queue = MutableLiveData<List<Track>>(emptyList())
    val queue: LiveData<List<Track>> = _queue

    private val _sleepTimerRemainingMs = MutableLiveData<Long>(-1L)
    val sleepTimerRemainingMs: LiveData<Long> = _sleepTimerRemainingMs

    private val _searchQuery = MutableLiveData<String>("")
    val searchQuery: LiveData<String> = _searchQuery

    // ── Library (albums / artists / genres) ───────────────────────────────────

    private val _library = MutableLiveData<MusicLibrary.Library>(
        MusicLibrary.Library(emptyList(), emptyList(), emptyList(), emptyList()))
    val library: LiveData<MusicLibrary.Library> = _library

    private val _albums  = MutableLiveData<List<Album>>(emptyList())
    val albums:  LiveData<List<Album>>  = _albums

    private val _artists = MutableLiveData<List<Artist>>(emptyList())
    val artists: LiveData<List<Artist>> = _artists

    private val _genres  = MutableLiveData<List<Genre>>(emptyList())
    val genres:  LiveData<List<Genre>>  = _genres

    private val _recentlyPlayed = MutableLiveData<List<Track>>(emptyList())
    val recentlyPlayed: LiveData<List<Track>> = _recentlyPlayed

    private val _mostPlayed = MutableLiveData<List<Track>>(emptyList())
    val mostPlayed: LiveData<List<Track>> = _mostPlayed

    // ── Playlists (Room) ──────────────────────────────────────────────────────

    private val db get() = AppDatabase.getInstance(getApplication())

    val playlists: LiveData<List<PlaylistEntity>> =
        db.playlistDao().getAllPlaylists().asLiveData()

    // ── Loading ───────────────────────────────────────────────────────────────

    private var loadTracksJob: Job? = null
    private var scanOwner: Any? = null

    private val _isScanning = MutableLiveData<Boolean>(false)
    val isScanning: LiveData<Boolean> = _isScanning

    fun loadTracks(sortOrder: String = "title", onFinished: (Int?) -> Unit = {}) {
        val owner = Any()
        scanOwner = owner
        loadTracksJob?.cancel()
        loadTracksJob = viewModelScope.launch {
            _isScanning.value = true
            val resultAndLibrary = try {
                withContext(Dispatchers.IO) {
                    val result = MediaStoreScanner.loadTracks(getApplication(), sortOrder)
                    result to libraryWithCachedArtwork(MusicLibrary.build(result))
                }
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (_: Exception) {
                null
            }
            if (scanOwner !== owner) return@launch
            if (resultAndLibrary == null || !MediaStoreScanner.hasAudioPermission(getApplication())) {
                _isScanning.value = false
                if (scanOwner === owner) onFinished(null)
                return@launch
            }

            val (result, merged) = resultAndLibrary
            _tracks.value = result
            _library.value = merged
            _albums.value = merged.albums
            _artists.value = merged.artists
            _genres.value = merged.genres
            publishSmartPlaylists(result)
            _isScanning.value = false
            if (scanOwner !== owner) return@launch
            onFinished(result.size)

            withContext(Dispatchers.IO) {
                delay(2000) // Let initial display settle before optional enrichment.
                for (track in result) {
                    if (!MediaStoreScanner.hasAudioPermission(getApplication())) break
                    if (track.albumArtUri != track.mediaStoreAlbumArtUri) continue
                    MediaStoreScanner.enrichTrack(getApplication(), track)
                    delay(150)
                }
            }
        }
    }

    // Merge optional album cache entries off-main; cancellation is not a cache miss.
    private suspend fun libraryWithCachedArtwork(lib: MusicLibrary.Library): MusicLibrary.Library =
        try {
            val db = com.example.dpadplayer.db.AppDatabase.getInstance(getApplication())
            val caches = db.albumCacheDao().getAll()
            if (caches.isNotEmpty()) {
                val cacheByAlbumId = caches.associateBy { it.albumId }
                val albums = lib.albums.map { album ->
                    val anyId = album.songs.firstOrNull()?.albumId ?: 0L
                    val c = cacheByAlbumId[anyId]
                    if (c != null && c.artPath.isNotBlank()) {
                        album.copy(albumArtUri = android.net.Uri.fromFile(java.io.File(c.artPath)))
                    } else album
                }
                lib.copy(albums = albums)
            } else lib
        } catch (canceled: CancellationException) {
            throw canceled
        } catch (_: Exception) {
            lib
        }

    override fun onCleared() {
        super.onCleared()
        loadTracksJob?.cancel()
        // Clear any scanner scope if it was set to this viewModelScope
        if (MediaStoreScanner.scope === viewModelScope) MediaStoreScanner.scope = null
    }

    init {
        // Do not set MediaStoreScanner.scope here; application-level scope will be
        // provided by the Application subclass so cache writes survive ViewModel
        // lifecycles.
    }

    init {
        // Observe artwork events and update the library UI when new album art appears
        viewModelScope.launch(Dispatchers.Main) {
            ArtRepository.artEvents.collect { ev ->
                val currentLib = _library.value ?: return@collect
                val albumId = ev.albumId
                if (albumId <= 0L) return@collect
                val albums = currentLib.albums
                var changed = false
                val newAlbums = albums.map { album ->
                    val hasTrack = album.songs.any { it.albumId == albumId }
                    if (!hasTrack) return@map album
                    val cached = ArtRepository.getCachedAlbumArt(getApplication(), albumId)
                    if (cached != null && cached != album.albumArtUri) {
                        changed = true
                        album.copy(albumArtUri = cached)
                    } else album
                }
                if (changed) {
                    val newLib = currentLib.copy(albums = newAlbums)
                    _library.value = newLib
                    _albums.value = newAlbums
                }
            }
        }

        viewModelScope.launch(Dispatchers.IO) {
            db.playStatsDao().observeAll().collectLatest { stats ->
                val currentTracks = _tracks.value ?: emptyList()
                publishSmartPlaylistsFromStats(stats, currentTracks)
            }
        }

        // Separate collector for metadata events so both flows are observed concurrently
        viewModelScope.launch(Dispatchers.Main) {
            val pending = java.util.IdentityHashMap<Track, Track>()
            var flushJob: Job? = null

            fun flushPending() {
                val currentTracks = _tracks.value ?: return
                if (pending.isEmpty()) return
                var changed = false
                val updated = currentTracks.map { old ->
                    // A MediaStore numeric ID is only unique on its own volume.
                    // Even the same URI from a fresh scan is a different snapshot.
                    val replacement = pending[old] ?: return@map old
                    if (replacement != old) {
                        changed = true
                        replacement
                    } else old
                }
                pending.clear()
                if (changed) {
                    val lib = MusicLibrary.build(updated)
                    _tracks.value = updated
                    _library.value = lib
                    _albums.value = lib.albums
                    _artists.value = lib.artists
                    _genres.value = lib.genres
                    publishSmartPlaylists(updated)
                }
            }

            ArtRepository.metaEvents.collect { ev ->
                pending[ev.original] = ev.enriched
                if (flushJob == null || flushJob?.isCompleted == true) {
                    flushJob = launch(Dispatchers.Main) {
                        delay(300)
                        flushPending()
                    }
                }
            }
        }
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query.trim()
    }

    private fun publishSmartPlaylists(tracks: List<Track>) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val stats = db.playStatsDao().getAll()
                publishSmartPlaylistsFromStats(stats, tracks)
            } catch (_: Exception) {
                _recentlyPlayed.postValue(emptyList())
                _mostPlayed.postValue(emptyList())
            }
        }
    }

    private fun publishSmartPlaylistsFromStats(stats: List<PlayStatEntity>, tracks: List<Track>) {
        val trackMap = tracks.associateBy { it.id }
        val recent = stats
            .sortedByDescending { it.lastPlayedAt }
            .mapNotNull { trackMap[it.trackId] }
            .take(100)
        val most = stats
            .sortedByDescending { it.playCount }
            .mapNotNull { trackMap[it.trackId] }
            .take(100)
        _recentlyPlayed.postValue(recent)
        _mostPlayed.postValue(most)
    }

    // ── Playlist operations ───────────────────────────────────────────────────

    // A change of light or dark can rebuild the screen that asked for it: a save begun is finished all the same.
    private val savingContext = Dispatchers.IO + NonCancellable

    suspend fun createPlaylist(name: String, tracks: List<Track> = emptyList()): Boolean =
        withContext(savingContext) {
            try {
                db.playlistDao().createWithTracks(name, tracks.map { it.id })
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
        }

    suspend fun renamePlaylist(playlistId: Long, newName: String): Boolean =
        withContext(savingContext) { db.playlistDao().renamePlaylist(playlistId, newName) == 1 }

    suspend fun deletePlaylist(playlistId: Long): Boolean =
        withContext(savingContext) { db.playlistDao().deletePlaylist(playlistId) == 1 }

    suspend fun addTracksToPlaylist(playlistId: Long, newTracks: List<Track>): Boolean =
        withContext(savingContext) {
            try {
                db.playlistDao().appendTracks(playlistId, newTracks.map { it.id })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
        }

    suspend fun playlistRowVersion(playlistId: Long): List<Long> =
        db.playlistDao().getSongsForPlaylistOnce(playlistId).map { it.rowId }

    suspend fun rewritePlaylist(playlistId: Long, expectedRows: List<Long>, newTracks: List<Track>): Boolean {
        if (newTracks.isEmpty()) return false
        return withContext(savingContext) {
            db.playlistDao().replaceSongs(playlistId, expectedRows, newTracks.mapIndexed { i, t ->
                PlaylistSongEntity(playlistId = playlistId, trackId = t.id, position = i)
            })
        }
    }

    data class PlaylistSlot(val rowId: Long, val track: Track)

    suspend fun removePlaylistSlot(playlistId: Long, slot: PlaylistSlot): Boolean =
        withContext(savingContext) { db.playlistDao().removePlaylistSlot(playlistId, slot.rowId, slot.track.id) == 1 }

    /** Resolve only unambiguous media IDs; don't substitute another volume's track. */
    private fun resolvePlaylistSlots(rows: List<PlaylistSongEntity>): List<PlaylistSlot> {
        val trackMap = _tracks.value.orEmpty().groupBy { it.id }
        return rows.mapNotNull { row ->
            trackMap[row.trackId]?.singleOrNull()?.let { PlaylistSlot(row.rowId, it) }
        }
    }

    suspend fun resolvePlaylistSlots(playlistId: Long): List<PlaylistSlot> =
        resolvePlaylistSlots(db.playlistDao().getSongsForPlaylistOnce(playlistId))

    suspend fun resolveTracksForExport(playlistId: Long): List<Track>? {
        val rows = db.playlistDao().rowsForExport(playlistId) ?: return null
        val trackMap = (_tracks.value ?: emptyList()).groupBy { it.id }
        return rows.map { row -> trackMap[row.trackId]?.singleOrNull() ?: return null }
    }

    fun observePlaylistSlots(playlistId: Long): LiveData<List<PlaylistSlot>> {
        val rows = db.playlistDao().getSongsForPlaylist(playlistId).asLiveData()
        return MediatorLiveData<List<PlaylistSlot>>().apply {
            fun publish() { value = resolvePlaylistSlots(rows.value.orEmpty()) }
            addSource(rows) { publish() }
            addSource(_tracks) { publish() }
        }
    }

    // ── Setters (called by MainActivity from service callbacks) ───────────────

    fun setCurrentIndex(index: Int) { _currentIndex.value = index }
    fun setPlaying(playing: Boolean) { _isPlaying.value = playing }
    fun setPosition(pos: Long)       { _position.value = pos }
    fun setRepeatMode(mode: Int)     { _repeatMode.value = mode }
    fun setShuffleOn(on: Boolean)    { _shuffleOn.value = on }
    fun setQueue(q: List<Track>)     { _queue.value = q }
    fun setSleepTimerRemainingMs(remainingMs: Long) { _sleepTimerRemainingMs.value = remainingMs }

    companion object {
        const val REPEAT_OFF = 0
        const val REPEAT_ALL = 1
        const val REPEAT_ONE = 2

        fun filterTracks(tracks: List<Track>, query: String): List<Track> {
            val q = query.normalizedQuery()
            if (q.isEmpty()) return tracks
            return tracks.filter { t ->
                t.title.normalizedContains(q) ||
                    t.artist.normalizedContains(q) ||
                    t.album.normalizedContains(q) ||
                    t.genre.normalizedContains(q) ||
                    t.filePath.normalizedContains(q)
            }
        }

        fun filterAlbums(albums: List<Album>, query: String): List<Album> {
            val q = query.normalizedQuery()
            if (q.isEmpty()) return albums
            return albums.filter { a ->
                a.name.normalizedContains(q) ||
                    a.artist.normalizedContains(q) ||
                    a.year.toString().normalizedContains(q) ||
                    a.songs.any { s ->
                        s.title.normalizedContains(q) || s.artist.normalizedContains(q)
                    }
            }
        }

        fun filterArtists(artists: List<Artist>, query: String): List<Artist> {
            val q = query.normalizedQuery()
            if (q.isEmpty()) return artists
            return artists.filter { a ->
                a.name.normalizedContains(q) ||
                    a.albums.any { it.name.normalizedContains(q) } ||
                    a.songs.any { it.title.normalizedContains(q) }
            }
        }

        fun filterGenres(genres: List<Genre>, query: String): List<Genre> {
            val q = query.normalizedQuery()
            if (q.isEmpty()) return genres
            return genres.filter { g ->
                g.name.normalizedContains(q) ||
                    g.songs.any { it.title.normalizedContains(q) || it.artist.normalizedContains(q) }
            }
        }

        fun filterPlaylists(playlists: List<PlaylistEntity>, query: String): List<PlaylistEntity> {
            val q = query.normalizedQuery()
            if (q.isEmpty()) return playlists
            return playlists.filter { it.name.normalizedContains(q) }
        }

        fun filterFolders(folders: List<String>, query: String): List<String> {
            val q = query.normalizedQuery()
            if (q.isEmpty()) return folders
            return folders.filter { it.normalizedContains(q) }
        }

        private fun String.normalizedQuery(): String = trim().lowercase()
        private fun String.normalizedContains(query: String): Boolean = lowercase().contains(query)
    }
}
