package com.example.dpadplayer

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton

/** The artist's albums and songs are explicit sections in a bounded, recycled list.
 * The old two wrap-content RecyclerViews inside a scroll view inflated entire collections. */
class ArtistDetailFragment : Fragment() {
    companion object {
        const val ARG_ARTIST_ID = "artist_id"
        fun newInstance(artistId: String) = ArtistDetailFragment().apply {
            arguments = Bundle().also { it.putString(ARG_ARTIST_ID, artistId) }
        }
    }
    private val viewModel: MusicViewModel by activityViewModels()
    private var showSongs = false
    private var switchSection: ((Boolean) -> Unit)? = null
    internal fun selectSongs(songs: Boolean) { switchSection?.invoke(songs) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showSongs = savedInstanceState?.getBoolean("artist_songs") ?: false
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("artist_songs", showSongs)
        super.onSaveInstanceState(outState)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View =
        inflater.inflate(R.layout.fragment_artist_detail, container, false)

    override fun onDestroyView() {
        switchSection = null
        super.onDestroyView()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val artistId = arguments?.getString(ARG_ARTIST_ID) ?: return
        val btnBack = view.findViewById<MaterialButton>(R.id.btn_back)
        val tvName = view.findViewById<TextView>(R.id.tv_artist_name)
        val albums = view.findViewById<TextView>(R.id.artist_albums)
        val songs = view.findViewById<TextView>(R.id.artist_songs)
        val recycler = view.findViewById<RecyclerView>(R.id.recycler_artist)
        val stateRoot = view.findViewById<View>(R.id.state_container)
        val sections = view.findViewById<View>(R.id.artist_sections)
        btnBack.setOnClickListener { parentFragmentManager.popBackStack() }
        btnBack.setupDpadItem(onFocusChanged = materialButtonFocusChangeHandler(btnBack)) { parentFragmentManager.popBackStack() }
        val layoutManager = FocusLinearLayoutManager(requireContext())
        recycler.layoutManager = layoutManager
        var shownArtist: Artist? = null
        var albumPosition = 0
        var songPosition = 0
        var sectionRevision = 0L
        val albumAdapter = AlbumAdapter(emptyList()) { album ->
            (activity as? MainActivity)?.openAlbumDetail(album)
        }
        val songAdapter = TrackAdapter(emptyList(), onTrackClick = { index ->
            val original = shownArtist?.songs?.getOrNull(index) ?: return@TrackAdapter
            val latest = viewModel.artists.value?.find { it.id == artistId }?.songs ?: return@TrackAdapter
            if (latest.getOrNull(index)?.uri == original.uri) {
                (activity as? MainActivity)?.playTracks(latest, index)
            }
        }, onMenuClick = { anchor, track, _ -> (activity as? MainActivity)?.showTrackMenu(anchor, track) })

        layoutManager.onFocusPosition = { if (showSongs) songPosition = it else albumPosition = it }

        fun refreshSection(focus: Boolean) {
            val artist = shownArtist
            val revision = ++sectionRevision
            albums.isActivated = !showSongs
            songs.isActivated = showSongs
            val primary = resolveColor(requireContext(), com.google.android.material.R.attr.colorPrimary)
            val normal = resolveColor(requireContext(), com.google.android.material.R.attr.colorOnSurface)
            albums.setTextColor(if (showSongs) normal else primary)
            songs.setTextColor(if (showSongs) primary else normal)
            albums.text = "← " + getString(R.string.section_albums) + " (${artist?.albums?.size ?: 0})"
            songs.text = getString(R.string.menu_songs) + " (${artist?.songs?.size ?: 0}) →"
            val chosen = if (showSongs) songAdapter else albumAdapter
            if (recycler.adapter !== chosen) recycler.adapter = chosen
            val count = chosen.itemCount
            stateRoot.visibility = if (count == 0) View.VISIBLE else View.GONE
            recycler.visibility = if (count == 0) View.GONE else View.VISIBLE
            if (count == 0) {
                StateViewBinder(stateRoot).showEmpty(
                    titleText = getString(R.string.empty_title_artist_empty),
                    bodyText = getString(R.string.empty_body_artist_empty),
                    iconRes = R.drawable.ic_person)
                if (focus) btnBack.requestFocus()
            } else if (focus) {
                val position = (if (showSongs) songPosition else albumPosition).coerceIn(0, count - 1)
                recycler.scrollToPosition(position)
                recycler.post {
                    if (this.view !== view || revision != sectionRevision) return@post
                    val child = layoutManager.findViewByPosition(position) ?: recycler.getChildAt(0)
                    (child?.findViewById<View?>(R.id.clickable_item) ?: child)?.requestFocus()
                }
            }
        }

        switchSection = { toSongs ->
            if (showSongs != toSongs) {
                showSongs = toSongs
                refreshSection(true)
            }
        }
        albums.setOnClickListener { selectSongs(false) }
        songs.setOnClickListener { selectSongs(true) }
        var focusRequested = false
        viewModel.artists.observe(viewLifecycleOwner) { artists ->
            val artist = artists.find { it.id == artistId }
            shownArtist = artist
            tvName.text = artist?.name ?: getString(R.string.menu_artists)
            sections.visibility = if (artist == null) View.GONE else View.VISIBLE
            albumAdapter.update(artist?.albums.orEmpty())
            songAdapter.updateTracks(artist?.songs.orEmpty())
            songAdapter.setSelectedSource((activity as? MainActivity)?.currentTrack()?.uri)
            if (!focusRequested && artist?.albums.isNullOrEmpty() && !artist?.songs.isNullOrEmpty()) showSongs = true
            refreshSection(!focusRequested)
            focusRequested = artist != null
        }
        viewModel.currentIndex.observe(viewLifecycleOwner) {
            songAdapter.setSelectedSource((activity as? MainActivity)?.currentTrack()?.uri)
        }
        viewModel.queue.observe(viewLifecycleOwner) {
            songAdapter.setSelectedSource((activity as? MainActivity)?.currentTrack()?.uri)
        }
    }
}
