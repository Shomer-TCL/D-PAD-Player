package com.example.dpadplayer

import android.app.AlertDialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.recyclerview.widget.RecyclerView
import com.example.dpadplayer.db.PlaylistEntity
import com.example.dpadplayer.dpad.PageMenuHost
import com.example.dpadplayer.playback.Track
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.lifecycle.lifecycleScope

/**
 * Shows songs in a single playlist with rename/delete options.
 * Pass [ARG_PLAYLIST_ID] as the playlist's Room ID.
 */
class PlaylistDetailFragment : Fragment(), PageMenuHost {

    companion object {
        const val ARG_PLAYLIST_ID = "playlist_id"
        fun newInstance(playlistId: Long) = PlaylistDetailFragment().apply {
            arguments = Bundle().also { it.putLong(ARG_PLAYLIST_ID, playlistId) }
        }
    }

    private val viewModel: MusicViewModel by activityViewModels()
    private var playlistId = -1L
    private val importM3uLauncher =
        registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) importM3u(uri)
        }
    private val exportM3uLauncher =
        registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("audio/x-mpegurl")) { uri ->
            if (uri != null) exportM3u(uri)
        }

    private fun launchM3uPicker() {
        importM3uLauncher.launch(arrayOf("audio/x-mpegurl", "audio/mpegurl", "application/vnd.apple.mpegurl", "*/*"))
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View =
        inflater.inflate(R.layout.fragment_playlist_detail, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        playlistId = arguments?.getLong(ARG_PLAYLIST_ID, -1L) ?: -1L
        if (playlistId < 0) return

        val btnBack    = view.findViewById<MaterialButton>(R.id.btn_back)
        val tvTitle    = view.findViewById<TextView>(R.id.tv_playlist_title)
        val btnMenu    = view.findViewById<MaterialButton>(R.id.btn_playlist_menu)
        val recycler   = view.findViewById<RecyclerView>(R.id.recycler_playlist)

        btnBack.setOnClickListener { parentFragmentManager.popBackStack() }
        applyPlayerControlFocusBackground(btnBack)
        btnBack.setupDpadItem(onFocusChanged = materialButtonFocusChangeHandler(btnBack)) {
            parentFragmentManager.popBackStack()
        }

        var playlistSlots: List<MusicViewModel.PlaylistSlot> = emptyList()
        val owner = viewLifecycleOwner
        var playbackRequest = 0L
        val adapter = TrackAdapter(
            items = emptyList(),
            onTrackClick = play@{ index ->
                val selected = playlistSlots.getOrNull(index) ?: return@play
                val request = ++playbackRequest
                owner.lifecycleScope.launch {
                    val latest = try {
                        viewModel.resolvePlaylistSlots(playlistId)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        emptyList()
                    }
                    if (request != playbackRequest || viewLifecycleOwnerLiveData.value !== owner || !isResumed) return@launch
                    val currentIndex = latest.indexOfFirst { slot ->
                        slot.rowId == selected.rowId && slot.track.uri == selected.track.uri
                    }
                    if (currentIndex < 0) toast(getString(R.string.msg_playlist_slot_changed))
                    else (activity as? MainActivity)?.playTracks(latest.map { it.track }, currentIndex)
                }
            },
            onMenuClick = { anchor, track, _ ->
                (activity as? MainActivity)?.showTrackMenu(anchor, track)
            }
        )
        var playlistTracks: List<Track> = emptyList()
        fun updatePlayingTrack() {
            val currentTrackUri = (activity as? MainActivity)?.currentTrack()?.uri
            adapter.setSelectedIndex(
                if (currentTrackUri == null) -1 else playlistTracks.indexOfFirst { it.uri == currentTrackUri }
            )
        }
        adapter.menuClickListener = menu@{ anchor, track, index ->
            val selected = playlistSlots.getOrNull(index)?.takeIf { it.track.uri == track.uri } ?: return@menu
            val popup = android.widget.PopupMenu(requireContext(), anchor)
            popup.menu.add(0, 1, 0, getString(R.string.action_remove_playlist_slot))
            popup.menu.add(0, 2, 1, getString(R.string.native_details))
            popup.menu.add(0, 3, 2, getString(R.string.native_playlist_options))
            popup.setOnMenuItemClickListener { item ->
                if (viewLifecycleOwnerLiveData.value !== owner) false
                else if (item.itemId == 2) {
                    (activity as? MainActivity)?.showTrackDetails(track)
                    true
                } else if (item.itemId == 3) {
                    showOverflowMenu(btnMenu)
                    true
                } else if (item.itemId == 1) {
                    owner.lifecycleScope.launch {
                        val removed = try {
                            viewModel.removePlaylistSlot(playlistId, selected)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            false
                        }
                        if (!removed) toast(getString(R.string.msg_playlist_slot_changed))
                    }
                    true
                } else false
            }
            popup.show()
        }
        recycler.adapter = adapter
        recycler.layoutManager = FocusLinearLayoutManager(requireContext())

        var focusRequested = false

        // Observe playlists for name updates
        viewModel.playlists.observe(viewLifecycleOwner) { list ->
            val pl = list.find { it.id == playlistId }
            tvTitle.text = pl?.name ?: "Playlist"
        }
        viewModel.currentIndex.observe(viewLifecycleOwner) { updatePlayingTrack() }
        viewModel.queue.observe(viewLifecycleOwner) { updatePlayingTrack() }

        // Observe playlist songs
        viewModel.observePlaylistSlots(playlistId).observe(viewLifecycleOwner) { slots ->
            playlistSlots = slots
            val tracks = slots.map { it.track }
            playlistTracks = tracks
            adapter.updateTracks(tracks, slots.map { it.rowId })
            updatePlayingTrack()
            bindListState(
                root = view,
                itemCount = tracks.size,
                isLoading = false,
                isSearching = false,
                query = "",
                emptyTitle = getString(R.string.empty_title_playlist_empty),
                emptyBody = getString(R.string.empty_body_playlist_empty),
                emptyIcon = R.drawable.ic_playlist_play,
                actionLabel = getString(R.string.menu_import_m3u),
                onAction = { launchM3uPicker() }
            )
            if (!focusRequested) {
                focusRequested = true
                recycler.post {
                    if (tracks.isEmpty()) {
                        val importAction = view.findViewById<View>(R.id.state_action)
                        if (importAction.visibility == View.VISIBLE && importAction.requestFocus()) return@post
                    }
                    val first = recycler.layoutManager?.findViewByPosition(0) ?: recycler.getChildAt(0)
                    (first?.findViewById<View?>(R.id.clickable_item) ?: first)?.requestFocus()
                }
            }
        }

        // Overflow menu: rename / delete / import / export
        applyPlayerControlFocusBackground(btnMenu)
        btnMenu.setupDpadItem(onFocusChanged = materialButtonFocusChangeHandler(btnMenu)) {
            showOverflowMenu(btnMenu)
        }
        btnMenu.setOnClickListener { anchor -> showOverflowMenu(anchor) }
    }

    /** Left soft key / Menu with no row menu in reach: open the playlist's overflow menu. */
    override fun showPageMenu(): Boolean {
        val anchor = view?.findViewById<View?>(R.id.btn_playlist_menu) ?: return false
        if (anchor.visibility != View.VISIBLE) return false
        showOverflowMenu(anchor)
        return true
    }

    private fun showOverflowMenu(anchor: android.view.View) {
        val popup = PopupMenu(requireContext(), anchor)
        popup.menu.add(0, 1, 0, getString(R.string.action_rename))
        popup.menu.add(0, 2, 1, getString(R.string.menu_delete_playlist))
        popup.menu.add(0, 3, 2, getString(R.string.menu_import_m3u))
        popup.menu.add(0, 4, 3, getString(R.string.menu_export_m3u))
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> showRenameDialog()
                2 -> confirmDelete()
                3 -> launchM3uPicker()
                4 -> {
                    val name = viewModel.playlists.value?.find { it.id == playlistId }?.name
                        ?: getString(R.string.menu_playlists)
                    exportM3uLauncher.launch("$name.m3u")
                }
            }
            true
        }
        popup.show()
    }

    private fun importM3u(uri: android.net.Uri) {
        val ctx = context?.applicationContext ?: return
        val owner = viewLifecycleOwnerLiveData.value ?: return
        val id = playlistId
        if (id < 0) return
        owner.lifecycleScope.launch {
            // Bind consent to the rows visible at admission, before a slow document read.
            val expectedRows = try {
                viewModel.playlistRowVersion(id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                toast(getString(R.string.msg_m3u_import_failed))
                return@launch
            }
            val content = withContext(Dispatchers.IO) { PlaylistIo.readM3uFromUri(ctx, uri) }
            if (content.isNullOrBlank()) {
                toast(getString(R.string.msg_m3u_read_failed))
                return@launch
            }
            val allTracks = viewModel.tracks.value.orEmpty()
            val (resolved, skipped) = withContext(Dispatchers.Default) {
                val parsed = PlaylistIo.parseM3u(content)
                val matches = PlaylistIo.resolveEntriesToTracks(parsed.entries, allTracks)
                matches to (parsed.entries.size - matches.size)
            }
            if (resolved.isEmpty()) {
                toast(getString(R.string.msg_m3u_no_matches))
                return@launch
            }
            if (viewLifecycleOwnerLiveData.value !== owner ||
                !owner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) return@launch
            val rowsUnchanged = try {
                viewModel.playlistRowVersion(id) == expectedRows
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            if (viewLifecycleOwnerLiveData.value !== owner ||
                !owner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) return@launch
            if (!rowsUnchanged) {
                toast(getString(R.string.msg_m3u_import_failed))
                return@launch
            }
            AlertDialog.Builder(requireContext())
                .setTitle(R.string.dialog_m3u_replace_title)
                .setMessage(getString(R.string.dialog_m3u_replace_body, resolved.size, skipped))
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.action_replace_playlist) { _, _ ->
                    owner.lifecycleScope.launch {
                        val ok = try {
                            viewModel.rewritePlaylist(id, expectedRows, resolved)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            false
                        }
                        if (ok) toast(resources.getQuantityString(R.plurals.msg_m3u_imported, resolved.size, resolved.size))
                        else toast(getString(R.string.msg_m3u_import_failed))
                    }
                }.show()
        }
    }

    private fun exportM3u(uri: android.net.Uri) {
        val ctx = context?.applicationContext ?: return
        val owner = viewLifecycleOwnerLiveData.value ?: return
        val id = playlistId
        if (id < 0) return
        owner.lifecycleScope.launch {
            val name = viewModel.playlists.value?.find { it.id == id }?.name
                ?: getString(R.string.menu_playlists)
            val ok = try {
                val tracks = viewModel.resolveTracksForExport(id)
                tracks != null && withContext(Dispatchers.IO) {
                    PlaylistIo.writeM3uToUri(ctx, uri, PlaylistIo.buildM3uContent(name, tracks))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            toast(getString(if (ok) R.string.msg_m3u_exported else R.string.msg_m3u_export_failed))
        }
    }

    private fun showRenameDialog() {
        val editText = EditText(requireContext())
        val owner = viewLifecycleOwner
        val current = viewModel.playlists.value?.find { it.id == playlistId }?.name ?: ""
        editText.setText(current)
        editText.selectAll()
        editText.requestFocus()
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.dialog_rename_playlist_title)
            .setView(editText)
            .setPositiveButton(R.string.action_rename) { _, _ ->
                val newName = editText.text.toString().trim()
                if (newName.isEmpty()) {
                    toast(getString(R.string.msg_playlist_rename_empty))
                } else if (newName != current) {
                    if (viewLifecycleOwnerLiveData.value !== owner) return@setPositiveButton
                    owner.lifecycleScope.launch {
                        val renamed = playlistMutation { viewModel.renamePlaylist(playlistId, newName) }
                        if (viewLifecycleOwnerLiveData.value !== owner) return@launch
                        if (renamed) toast(getString(R.string.msg_playlist_renamed, newName))
                        else toast(getString(R.string.msg_playlist_change_failed))
                    }
                }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun confirmDelete() {
        val owner = viewLifecycleOwner
        val name = viewModel.playlists.value?.find { it.id == playlistId }?.name ?: ""
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.dialog_delete_playlist_title)
            .setMessage(getString(R.string.dialog_delete_playlist_message, name))
            .setPositiveButton(R.string.dialog_delete) { _, _ ->
                if (viewLifecycleOwnerLiveData.value !== owner) return@setPositiveButton
                owner.lifecycleScope.launch {
                    val deleted = playlistMutation { viewModel.deletePlaylist(playlistId) }
                    if (viewLifecycleOwnerLiveData.value !== owner) return@launch
                    if (deleted) {
                        if (isResumed) parentFragmentManager.popBackStack()
                        toast(getString(R.string.msg_playlist_deleted, name))
                    } else toast(getString(R.string.msg_playlist_change_failed))
                }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private suspend fun playlistMutation(run: suspend () -> Boolean): Boolean =
        try {
            run()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }

    private fun toast(message: CharSequence) {
        (activity as? MainActivity)?.showMessage(message)
            ?: Toast.makeText(requireContext(), message, Toast.LENGTH_SHORT).show()
    }
}
