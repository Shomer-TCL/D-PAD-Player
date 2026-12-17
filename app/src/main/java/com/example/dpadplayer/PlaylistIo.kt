package com.example.dpadplayer

import android.content.Context
import android.net.Uri
import com.example.dpadplayer.playback.Track
import java.util.Locale

object PlaylistIo {

    data class ParsedPlaylist(
        val title: String?,
        val entries: List<String>,
    )

    fun parseM3u(content: String): ParsedPlaylist {
        val lines = content.removePrefix("\uFEFF").lineSequence()
        var title: String? = null
        val entries = mutableListOf<String>()

        for (raw in lines) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXTM3U", ignoreCase = true)) continue
            if (line.startsWith("#PLAYLIST:", ignoreCase = true)) {
                title = line.substringAfter(':').trim().ifBlank { null }
                continue
            }
            if (line.startsWith("#")) continue
            entries.add(line)
        }
        return ParsedPlaylist(title = title, entries = entries)
    }

    fun resolveEntriesToTracks(entries: List<String>, tracks: List<Track>): List<Track> {
        if (entries.isEmpty() || tracks.isEmpty()) return emptyList()

        val byUri = tracks.filter { it.uri != null }.groupBy { it.uri.toString() }
        val withPath = tracks.filter { it.filePath.isNotBlank() }
        val exactPaths = withPath.groupBy { it.filePath }
        val byPath = withPath.groupBy { normalizePath(it.filePath) }
        val byName = tracks.filter { it.filePath.isNotBlank() }
            .groupBy { fileNameFromPath(it.filePath).lowercase(Locale.US) }

        val resolved = mutableListOf<Track>()
        for (entry in entries) {
            val exactUri = byUri[entry]?.singleOrNull()
            if (exactUri != null) {
                resolved.add(exactUri)
                continue
            }
            val source = if (entry.startsWith("file:", ignoreCase = true)) {
                val fileUri = Uri.parse(entry)
                if (!fileUri.authority.isNullOrEmpty() &&
                    !fileUri.authority.equals("localhost", ignoreCase = true)) continue
                fileUri.path ?: continue
            } else {
                // Do not interpret a remote or unknown URI as a same-named local track.
                if (entry.contains("://") || entry.startsWith("content:", ignoreCase = true)) continue
                entry
            }
            val exact = exactPaths[source]
            if (exact != null) {
                exact.singleOrNull()?.let { resolved.add(it) }
                continue
            }
            val matches = byPath[normalizePath(source)]
            val direct = matches?.singleOrNull()
            if (direct != null) {
                resolved.add(direct)
                continue
            }
            if (matches != null) continue
            val fileName = fileNameFromPath(source).lowercase(Locale.US)
            val match = byName[fileName]?.singleOrNull()
            if (match != null) resolved.add(match)
        }
        return resolved
    }

    private fun oneLine(value: String): String = value.replace('\r', ' ').replace('\n', ' ')

    fun buildM3uContent(playlistName: String, tracks: List<Track>): String {
        val builder = StringBuilder()
        builder.append("#EXTM3U\n")
        builder.append("#PLAYLIST:").append(oneLine(playlistName)).append('\n')
        for (track in tracks) {
            val seconds = (track.duration / 1000L).coerceAtLeast(0L)
            builder.append("#EXTINF:")
                .append(seconds)
                .append(',')
                .append(oneLine(track.artist))
                .append(" - ")
                .append(oneLine(track.title))
                .append('\n')
            val path = track.filePath
            // A path the parser would trim or treat as a directive cannot round-trip as text.
            val entry = path.takeIf {
                it.isNotBlank() && it == it.trim() && !it.startsWith("#") && '\r' !in it && '\n' !in it
            } ?: requireNotNull(track.uri).toString()
            require(entry.isNotBlank() && '\r' !in entry && '\n' !in entry)
            builder.append(entry).append('\n')
        }
        return builder.toString()
    }

    fun writeM3uToUri(context: Context, uri: Uri, content: String): Boolean {
        return try {
            val stream = context.contentResolver.openOutputStream(uri) ?: return false
            stream.use { out -> out.write(content.toByteArray(Charsets.UTF_8)) }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun readM3uFromUri(context: Context, uri: Uri): String? {
        return try {
            val stream = context.contentResolver.openInputStream(uri) ?: return null
            stream.bufferedReader(Charsets.UTF_8).use { input ->
                val result = StringBuilder()
                val buffer = CharArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (count == 0) return null
                    if (result.length + count > 2_000_000) return null
                    result.append(buffer, 0, count)
                }
                result.toString()
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun normalizePath(path: String): String {
        return path
            .replace('\\', '/')
            .trim()
            .lowercase(Locale.US)
    }

    private fun fileNameFromPath(path: String): String {
        if (path.isBlank()) return ""
        val cleaned = path.replace('\\', '/')
        return cleaned.substringAfterLast('/')
    }
}
