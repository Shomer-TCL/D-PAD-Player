package com.example.dpadplayer

import android.Manifest
import android.content.ContentUris
import android.content.Context
// MediaMetadataRetriever was previously used; we now use jaudiotagger for robust tag parsing
import android.net.Uri
import android.os.Build
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import android.provider.MediaStore
import com.example.dpadplayer.playback.Track
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import java.io.File
import java.io.FileOutputStream
import com.example.dpadplayer.db.AppDatabase

/**
 * Scans all MediaStore audio volumes (external + internal) and enriches each
 * track with full ID3/VorbisComment metadata via MediaMetadataRetriever.
 *
 * Strategy (mirrors Auxio's approach, adapted for Android MediaStore):
 *  1. Query MediaStore for file URIs + basic columns (fast bulk read).
 *  2. For each file, open MediaMetadataRetriever to read proper ID3 tags:
 *       title, artist, albumArtist, album, track#, disc#, year, genre, sortTitle, etc.
 *  3. Fall back to MediaStore column values when a tag is absent.
 *  4. Include is_pending files (freshly copied via adb push) via setIncludePending.
 *  5. Filter: duration >= 30 s OR duration IS NULL (pending files have NULL duration).
 */
object MediaStoreScanner {

    /** Optional coroutine scope for background tasks (set by caller). If null a default IO scope is used. */
    @Volatile
    var scope: CoroutineScope? = null

    private val defaultScope: CoroutineScope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.IO) }


    fun hasAudioPermission(context: Context): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
            Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
        return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }

    suspend fun loadTracks(
        context: Context, sortOrder: String = "title", requireAllVolumes: Boolean = false
    ): List<Track> {
        if (!hasAudioPermission(context)) throw SecurityException("Audio permission unavailable")
        val raw = collectRawRows(context, requireAllVolumes)
        // Load track cache to avoid re-enriching files that were previously processed.
        val db = try { AppDatabase.getInstance(context) } catch (_: Exception) { null }
        val rawUris = raw.map { it.uri.toString() }
        val cacheRows = try {
            if (db != null && rawUris.isNotEmpty()) {
                rawUris.chunked(900).flatMap { chunk -> db.trackCacheDao().getBySourceUris(chunk) }
            } else emptyList()
        } catch (canceled: CancellationException) {
            throw canceled
        } catch (_: Exception) {
            // Cached enrichment is optional; MediaStore remains the source of the library.
            emptyList()
        }
        val cacheMap = cacheRows.associateBy { it.sourceUri }

        val coroutine = currentCoroutineContext()
        val tracks = raw.map { row ->
            coroutine.ensureActive()
            val cached = cacheMap[row.uri.toString()]
            if (cached != null) {
                // Build Track from cached metadata without opening the file
                val artUri = if (cached.albumArtPath.isNotBlank()) android.net.Uri.fromFile(File(cached.albumArtPath)) else Track.albumArtUri(cached.albumId)
                Track(
                    id = row.id,
                    uri = row.uri,
                    filePath = row.msData,
                    title = cached.title,
                    sortTitle = cached.sortTitle,
                    artist = cached.artist,
                    sortArtist = cached.sortArtist,
                    albumArtist = cached.albumArtist,
                    sortAlbumArtist = cached.sortAlbumArtist,
                    album = cached.album,
                    sortAlbum = cached.sortAlbum,
                    albumId = cached.albumId,
                    trackNumber = cached.trackNumber,
                    discNumber = cached.discNumber,
                    year = cached.year,
                    genre = cached.genre,
                    duration = cached.duration,
                    dateAdded = cached.dateAdded,
                    albumArtUri = artUri,
                    mediaStoreAlbumArtUri = Track.albumArtUri(row.msAlbumId),
                )
            } else {
                enrichWithRetriever(row)
            }
        }
        return applySortOrder(tracks, sortOrder)
    }

    // ── Step 1: MediaStore bulk query ─────────────────────────────────────────

    private data class RawRow(
        val id: Long,
        val uri: android.net.Uri,
        val msData: String,
        val msTitle: String,
        val msArtist: String,
        val msAlbum: String,
        val msAlbumId: Long,
        val msTrack: Int,
        val msDuration: Long,
        val msDateAdded: Long,
        val isInternal: Boolean,
    )

    private suspend fun collectRawRows(context: Context, requireAllVolumes: Boolean): List<RawRow> {
        val projection = arrayOf(
            MediaStore.Audio.AudioColumns._ID,
            MediaStore.Audio.AudioColumns.DATA,
            MediaStore.Audio.AudioColumns.TITLE,
            MediaStore.Audio.AudioColumns.ARTIST,
            MediaStore.Audio.AudioColumns.ALBUM,
            MediaStore.Audio.AudioColumns.ALBUM_ID,
            MediaStore.Audio.AudioColumns.TRACK,
            MediaStore.Audio.AudioColumns.DURATION,
            MediaStore.Audio.AudioColumns.DATE_ADDED,
            MediaStore.Audio.AudioColumns.IS_MUSIC,
        )

        val selection =
            "${MediaStore.Audio.AudioColumns.IS_MUSIC} != 0" +
            " AND (${MediaStore.Audio.AudioColumns.DURATION} >= 30000" +
            " OR ${MediaStore.Audio.AudioColumns.DURATION} IS NULL)"

        val baseUris = mutableListOf<Pair<android.net.Uri, Boolean>>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // Query each external MediaStore volume explicitly (includes removable SD cards)
            try {
                val volumes = MediaStore.getExternalVolumeNames(context)
                for (vol in volumes) {
                    baseUris.add(MediaStore.Audio.Media.getContentUri(vol) to false)
                }
            } catch (failure: Exception) {
                if (failure is CancellationException || requireAllVolumes) throw failure
                // A partial enumeration is not itself a complete set of known volumes.
                baseUris.clear()
            }
            if (baseUris.isEmpty()) {
                if (requireAllVolumes) throw IllegalStateException("Audio volumes unavailable")
                baseUris.add(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI to false)
            }
            // Always include internal volume as well
            baseUris.add(MediaStore.Audio.Media.INTERNAL_CONTENT_URI to true)
        } else {
            baseUris.add(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI to false)
            baseUris.add(MediaStore.Audio.Media.INTERNAL_CONTENT_URI to true)
        }

        val rows = mutableListOf<RawRow>()
        var externalScanSucceeded = false
        var volumesRead = 0
        val coroutine = currentCoroutineContext()

        for ((baseUri, isInternal) in baseUris) {
            coroutine.ensureActive()
            val volumeRows = linkedMapOf<android.net.Uri, RawRow>()
            try {
                val queryUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                    MediaStore.setIncludePending(baseUri) else baseUri
                val cursor = context.contentResolver.query(
                    queryUri, projection, selection, null,
                    "${MediaStore.Audio.AudioColumns.TITLE} ASC"
                ) ?: continue
                cursor.use { c ->
                    val colId       = c.getColumnIndexOrThrow(MediaStore.Audio.AudioColumns._ID)
                    val colData     = c.getColumnIndexOrThrow(MediaStore.Audio.AudioColumns.DATA)
                    val colTitle    = c.getColumnIndexOrThrow(MediaStore.Audio.AudioColumns.TITLE)
                    val colArtist   = c.getColumnIndexOrThrow(MediaStore.Audio.AudioColumns.ARTIST)
                    val colAlbum    = c.getColumnIndexOrThrow(MediaStore.Audio.AudioColumns.ALBUM)
                    val colAlbumId  = c.getColumnIndexOrThrow(MediaStore.Audio.AudioColumns.ALBUM_ID)
                    val colTrack    = c.getColumnIndexOrThrow(MediaStore.Audio.AudioColumns.TRACK)
                    val colDur      = c.getColumnIndexOrThrow(MediaStore.Audio.AudioColumns.DURATION)
                    val colAdded    = c.getColumnIndexOrThrow(MediaStore.Audio.AudioColumns.DATE_ADDED)

                    while (c.moveToNext()) {
                        coroutine.ensureActive()
                        val id = c.getLong(colId)
                        val rowUri = ContentUris.withAppendedId(baseUri, id)
                        if (rowUri in volumeRows) continue
                        volumeRows[rowUri] = RawRow(
                            id          = id,
                            uri         = rowUri,
                            msData      = c.getString(colData)    ?: "",
                            msTitle     = c.getString(colTitle)   ?: "",
                            msArtist    = c.getString(colArtist)  ?: "",
                            msAlbum     = c.getString(colAlbum)   ?: "",
                            msAlbumId   = c.getLong(colAlbumId),
                            msTrack     = c.getInt(colTrack),
                            msDuration  = c.getLong(colDur),
                            msDateAdded = c.getLong(colAdded),
                            isInternal  = isInternal,
                        )
                    }
                }
                rows.addAll(volumeRows.values)
                volumesRead++
                if (!isInternal) externalScanSucceeded = true
            } catch (canceled: CancellationException) {
                throw canceled
            } catch (_: Exception) { /* optional volume unavailable; discard partial rows */ }
            // Stagger queries across volumes to avoid overwhelming the system.
            delay(200)
        }
        if (!hasAudioPermission(context)) throw SecurityException("Audio permission unavailable")
        if (!externalScanSucceeded || (requireAllVolumes && volumesRead != baseUris.size)) {
            throw IllegalStateException("Audio library unavailable")
        }
        return rows
    }

    // ── Step 2: enrich with jaudiotagger (ID3/Vorbis tags) ─────────────────

    private fun enrichWithRetriever(row: RawRow): Track {
        var title       = row.msTitle.ifBlank { "Unknown" }
        var sortTitle   = title
        var artist      = row.msArtist.ifBlank { "Unknown Artist" }
        var sortArtist  = artist
        var albumArtist = artist
        var sortAlbumArtist = artist
        var album       = row.msAlbum.ifBlank { "Unknown Album" }
        var sortAlbum   = album
        val (msDiscNum, msTrackNum) = decodeMediaStoreTrack(row.msTrack)
        var trackNum    = msTrackNum
        var discNum     = msDiscNum
        var year        = 0
        var genre       = ""
        var duration    = row.msDuration
        val mediaStoreAlbumArtUri = Track.albumArtUri(row.msAlbumId)

        // Heavy per-file parsing (jaudiotagger/AudioFileIO) is intentionally
        // avoided during the bulk MediaStore scan because opening every file
        // causes large memory and file-descriptor pressure on devices with
        // large libraries. Tags and embedded artwork should be loaded lazily
        // via loadEmbeddedArtwork() or a dedicated per-track enrichment call.

        return Track(
            id              = row.id,
            uri             = row.uri,
            filePath        = row.msData,
            title           = title,
            sortTitle       = sortTitle,
            artist          = artist,
            sortArtist      = sortArtist,
            albumArtist     = albumArtist,
            sortAlbumArtist = sortAlbumArtist,
            album           = album,
            sortAlbum       = sortAlbum,
            albumId         = row.msAlbumId,
            trackNumber     = trackNum,
            discNumber      = discNum,
            year            = year,
            genre           = genre,
            duration        = duration,
            dateAdded       = row.msDateAdded,
            albumArtUri     = mediaStoreAlbumArtUri,
            mediaStoreAlbumArtUri = mediaStoreAlbumArtUri,
        )
    }

    internal fun decodeMediaStoreTrack(rawTrack: Int): Pair<Int, Int> {
        if (rawTrack <= 0) return 0 to 0
        if (rawTrack >= 1000) {
            // Many libraries encode this as disc * 1000 + track.
            val candidateDisc = rawTrack / 1000
            val candidateTrack = rawTrack % 1000
            if (candidateDisc in 1..99 && candidateTrack in 1..99) {
                return candidateDisc to candidateTrack
            }
        }
        return 0 to rawTrack
    }

    /**
     * Lazily extract and cache embedded album art for a single track.
     * Call this on a background thread when the track is first played or its
     * detail view is opened — NOT during the bulk library scan.
     */
    fun loadEmbeddedArtwork(context: Context, track: com.example.dpadplayer.playback.Track): Uri? {
        if (track.filePath.isBlank()) return null
        val cached = File(context.cacheDir, "album_art/track_${track.id}.jpg")
        if (cached.exists()) return Uri.fromFile(cached)
        return try {
            val readable = resolveReadableFile(context, track) ?: return null
            readable.use {
                val audioFile = AudioFileIO.read(it.file)
                val artwork = audioFile.tag?.firstArtwork ?: return null
                val bytes = artwork.binaryData ?: return null
                persistEmbeddedArtwork(context, track.id, bytes)
            }
        } catch (_: Exception) { null }
    }

    /**
     * Enrich a single Track by reading detailed tags and embedded artwork.
     * Returns a new Track instance with enriched fields, or the original if
     * enrichment fails.
     */
    fun enrichTrack(context: Context, track: com.example.dpadplayer.playback.Track): com.example.dpadplayer.playback.Track {
        if (track.filePath.isBlank()) return track
        var readable: ReadableFile? = null
        try {
            val source = resolveReadableFile(context, track) ?: return track
            readable = source
            val audioFile = AudioFileIO.read(source.file)
            val tag = audioFile.tag

            var title = track.title
            var sortTitle = track.sortTitle
            var artist = track.artist
            var sortArtist = track.sortArtist
            var albumArtist = track.albumArtist
            var sortAlbumArtist = track.sortAlbumArtist
            var album = track.album
            var sortAlbum = track.sortAlbum
            var trackNum = track.trackNumber
            var discNum = track.discNumber
            var year = track.year
            var genre = track.genre
            var duration = track.duration
            var albumArtUri = track.albumArtUri

            if (tag != null) {
                fun getStr(key: FieldKey) = tag.getFirst(key)?.trim()?.takeIf { it.isNotEmpty() }

                getStr(FieldKey.TITLE)?.let { title = it; sortTitle = it }
                getStr(FieldKey.TITLE_SORT)?.let { sortTitle = it }

                getStr(FieldKey.ARTIST)?.let { artist = it; sortArtist = it; albumArtist = it; sortAlbumArtist = it }
                getStr(FieldKey.ARTIST_SORT)?.let { sortArtist = it }

                getStr(FieldKey.ALBUM_ARTIST)?.let { albumArtist = it; sortAlbumArtist = it }
                getStr(FieldKey.ALBUM_ARTIST_SORT)?.let { sortAlbumArtist = it }

                getStr(FieldKey.ALBUM)?.let { album = it; sortAlbum = it }
                getStr(FieldKey.ALBUM_SORT)?.let { sortAlbum = it }

                getStr(FieldKey.GENRE)?.let { genre = it }
                getStr(FieldKey.YEAR)?.let { year = it.take(4).toIntOrNull() ?: year }

                getStr(FieldKey.TRACK)?.let { trackNum = it.substringBefore('/').trim().toIntOrNull() ?: trackNum }
                getStr(FieldKey.DISC_NO)?.let { discNum = it.substringBefore('/').trim().toIntOrNull() ?: discNum }

                // Artwork is extracted separately so a failure here doesn't lose all metadata
                try {
                    val artwork = tag.firstArtwork
                    if (artwork != null && artwork.binaryData != null) {
                        try {
                            val art = persistEmbeddedArtwork(context, track.id, artwork.binaryData, track.albumId)
                            if (art != null) albumArtUri = art
                        } catch (_: Exception) { android.util.Log.w("enrichTrack", "artwork persist failed") }
                    }
                } catch (_: Exception) { android.util.Log.w("enrichTrack", "artwork extraction failed") }
            }

            val header = audioFile.audioHeader
            if (header != null && header.trackLength > 0) {
                duration = header.trackLength * 1000L
            }

            val enriched = com.example.dpadplayer.playback.Track(
                id = track.id,
                uri = track.uri,
                filePath = track.filePath,
                title = title,
                sortTitle = sortTitle,
                artist = artist,
                sortArtist = sortArtist,
                albumArtist = albumArtist,
                sortAlbumArtist = sortAlbumArtist,
                album = album,
                sortAlbum = sortAlbum,
                albumId = track.albumId,
                trackNumber = trackNum,
                discNumber = discNum,
                year = year,
                genre = genre,
                duration = duration,
                dateAdded = track.dateAdded,
                albumArtUri = albumArtUri,
                mediaStoreAlbumArtUri = track.mediaStoreAlbumArtUri,
            )
            // Publish metadata event so UI/library can update incrementally
            try { ArtRepository.publishMetadata(MetadataEvent(track, enriched)) } catch (_: Exception) { }
            // Persist enriched track metadata to the track cache so we don't re-enrich on next start
            try {
                val db = AppDatabase.getInstance(context)
                val path = enriched.albumArtUri.path ?: ""
                val t = com.example.dpadplayer.db.TrackCacheEntity(
                    sourceUri = enriched.uri.toString(),
                    trackId = enriched.id,
                    title = enriched.title,
                    sortTitle = enriched.sortTitle,
                    artist = enriched.artist,
                    sortArtist = enriched.sortArtist,
                    albumArtist = enriched.albumArtist,
                    sortAlbumArtist = enriched.sortAlbumArtist,
                    album = enriched.album,
                    sortAlbum = enriched.sortAlbum,
                    albumId = enriched.albumId,
                    trackNumber = enriched.trackNumber,
                    discNumber = enriched.discNumber,
                    year = enriched.year,
                    genre = enriched.genre,
                    duration = enriched.duration,
                    dateAdded = enriched.dateAdded,
                    albumArtPath = path,
                )
                val writeScope = scope ?: defaultScope
                writeScope.launch(Dispatchers.IO) {
                    try { db.trackCacheDao().upsert(t) } catch (_: Exception) { }
                }
            } catch (_: Exception) { }
            return enriched
        } catch (e: Exception) {
            android.util.Log.e("enrichTrack", "enrich failed for ${track.id}", e)
            return track
        } finally {
            readable?.close()
        }
    }

    /**
     * Returns a readable [File] for the given track.
     * On scoped storage (Android 10+), direct file path access may be denied.
     * Falls back to copying via ContentResolver to app-private cache.
     */
    private class ReadableFile(val file: File, private val temporary: Boolean) : java.io.Closeable {
        override fun close() {
            if (temporary) runCatching { file.delete() }
        }
    }

    private fun resolveReadableFile(context: Context, track: com.example.dpadplayer.playback.Track): ReadableFile? {
        val f = File(track.filePath)
        if (f.canRead()) return ReadableFile(f, temporary = false)
        // A reader owns its scratch copy until it has finished parsing, even when another reader
        // is opening the same track at the same time.
        var scratch: ReadableFile? = null
        var copied = false
        return try {
            val copy = context.contentResolver.openInputStream(track.uri)?.use { input ->
                val tmpDir = File(context.cacheDir, "temp_enrich")
                tmpDir.mkdirs()
                val tmp = ReadableFile(File.createTempFile("track-", ".mp3", tmpDir), temporary = true)
                scratch = tmp
                FileOutputStream(tmp.file).use { output -> input.copyTo(output) }
                tmp
            }
            copied = copy != null
            copy
        } catch (_: Exception) {
            null
        } finally {
            if (!copied) scratch?.close()
        }
    }

    private fun persistEmbeddedArtwork(context: Context, trackId: Long, bytes: ByteArray, albumId: Long = 0L): Uri? {
        return try {
            val dir = File(context.cacheDir, "album_art")
            if (!dir.exists()) dir.mkdirs()
            val trackFile = File(dir, "track_$trackId.jpg")
            trackFile.writeBytes(bytes)
            // Also write album_<albumId>.jpg for quick album-level lookup (if albumId provided)
            var albumFileUri: Uri? = null
            if (albumId > 0) {
                try {
                    val albumFile = File(dir, "album_$albumId.jpg")
                    // overwrite with the latest track artwork (small cost but keeps album in sync)
                    albumFile.writeBytes(bytes)
                    albumFileUri = Uri.fromFile(albumFile)
                } catch (_: Exception) { /* ignore album write failures */ }
            }
            val trackUri = Uri.fromFile(trackFile)
            // Publish event with albumId if available
            ArtRepository.publishArtwork(ArtworkEvent(albumId, trackId, albumFileUri ?: trackUri))
            // Persist album cache entry in Room so data survives restarts
            try {
                val db = AppDatabase.getInstance(context)
                val albumName = /* best effort: try reading tag or fallback */ ""
                // We schedule a background write; don't block caller
                // write cache entry on a coroutine on IO
                try {
                    val writeScope = scope ?: defaultScope
                    writeScope.launch(Dispatchers.IO) {
                        try {
                            if (albumId > 0 && albumFileUri != null) {
                                val path = File(albumFileUri.path ?: "").absolutePath
                                db.albumCacheDao().upsert(
                                    com.example.dpadplayer.db.AlbumCacheEntity(
                                        albumId = albumId,
                                        name = albumName,
                                        artist = "",
                                        artPath = path,
                                    )
                                )
                            }
                        } catch (_: Exception) { /* ignore DB failures */ }
                    }
                } catch (_: Exception) { /* ignore */ }
            } catch (_: Exception) { /* ignore */ }
            trackUri
        } catch (_: Exception) {
            null
        }
    }

    // ── Step 3: sort ──────────────────────────────────────────────────────────

    private fun applySortOrder(tracks: List<Track>, sortOrder: String): List<Track> {
        return when (sortOrder) {
            "artist"     -> tracks.sortedWith(compareBy(
                { it.sortArtist.lowercase() }, { it.sortAlbum.lowercase() },
                { it.discNumber }, { it.trackNumber }, { it.sortTitle.lowercase() }))
            "album"      -> tracks.sortedWith(compareBy(
                { it.sortAlbum.lowercase() }, { it.discNumber },
                { it.trackNumber }, { it.sortTitle.lowercase() }))
            "date_added" -> tracks.sortedByDescending { it.dateAdded }
            "year"       -> tracks.sortedWith(compareByDescending<Track> { it.year }
                .thenBy { it.sortAlbum.lowercase() }
                .thenBy { it.discNumber }.thenBy { it.trackNumber })
            else         -> tracks.sortedBy { it.sortTitle.lowercase() }  // "title"
        }
    }
}
