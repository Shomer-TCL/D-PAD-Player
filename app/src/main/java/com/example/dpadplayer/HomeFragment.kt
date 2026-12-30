package com.example.dpadplayer

import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton

/**
 * iPod-style home screen: a simple list of music categories.
 * Each row navigates to the corresponding list screen.
 */
class HomeFragment : Fragment() {

    private val viewModel: MusicViewModel by activityViewModels()

    private lateinit var miniPlayer: MiniPlayerBinder
    private lateinit var librarySummary: TextView

    data class MenuItem(val labelRes: Int, val iconRes: Int, val tag: String)

    private var lastFocusedPos = 0
    private var needsInitialMenuFocus = true

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_home, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        lastFocusedPos = viewModel.homeMenuFocusPos
        needsInitialMenuFocus = true
        librarySummary = view.findViewById(R.id.tv_home_subtitle)

        val menuItems = listOf(
            MenuItem(R.string.menu_songs,     R.drawable.ic_music_note,    "songs"),
            MenuItem(R.string.menu_albums,    R.drawable.ic_album,         "albums"),
            MenuItem(R.string.menu_artists,   R.drawable.ic_account_circle,"artists"),
            MenuItem(R.string.menu_genres,    R.drawable.ic_genre,         "genres"),
            MenuItem(R.string.menu_playlists, R.drawable.ic_queue_music,   "playlists"),
            MenuItem(R.string.native_folders, R.drawable.ic_folder, "folders"),
            MenuItem(R.string.native_recent, R.drawable.ic_history, "recent"),
            MenuItem(R.string.native_most, R.drawable.ic_star, "most"),
            MenuItem(R.string.menu_settings,  R.drawable.ic_more_vert,     "settings"),
        )

        val recycler = view.findViewById<RecyclerView>(R.id.recycler_menu)
        val lm = FocusLinearLayoutManager(requireContext())
        lm.onFocusPosition = {
            lastFocusedPos = it
            viewModel.homeMenuFocusPos = it
        }
        recycler.layoutManager = lm
        recycler.adapter = HomeMenuAdapter(menuItems) { item ->
            when (item.tag) {
                "songs"     -> (activity as? MainActivity)?.openLibraryTab(0)
                "albums"    -> (activity as? MainActivity)?.openLibraryTab(1)
                "artists"   -> (activity as? MainActivity)?.openLibraryTab(2)
                "genres"    -> (activity as? MainActivity)?.openLibraryTab(3)
                "playlists" -> (activity as? MainActivity)?.openLibraryTab(4)
                "folders"   -> (activity as? MainActivity)?.openLibraryTab(5)
                "recent"    -> (activity as? MainActivity)?.openLibraryTab(6)
                "most"      -> (activity as? MainActivity)?.openLibraryTab(7)
                "settings"  -> (activity as? MainActivity)?.openSettings()
            }
        }

        miniPlayer = MiniPlayerBinder(view.findViewById(R.id.mini_player), requireActivity() as MainActivity)
            .attach(R.id.recycler_menu) { focusMenuItem(recycler) }

        // Request focus on the last-focused item once the recycler is laid out
        focusMenuItem(recycler)

        observeViewModel()
    }

    override fun onResume() {
        super.onResume()
        needsInitialMenuFocus = true
        val recycler = view?.findViewById<RecyclerView>(R.id.recycler_menu) ?: return
        focusMenuItem(recycler)
    }

    /**
     * Android can launch in touch mode, including the first startup on a flip phone.
     * requestFocus() cannot focus a non-touch-mode row then; the first physical OK's
     * down event may be consumed only to leave touch mode. Explicitly enter keypad
     * focus for the current menu row, before that physical key pair is dispatched.
     */
    internal fun ensureInitialKeypadFocus() {
        val recycler = view?.findViewById<RecyclerView>(R.id.recycler_menu) ?: return
        if (!needsInitialMenuFocus && !recycler.isInTouchMode) return
        focusMenuItem(recycler)
    }

    private fun focusMenuItem(recycler: RecyclerView) {
        val owner = view ?: return
        val host = activity as? MainActivity ?: return
        val keyEpoch = host.lastKeyAt
        var tries = 0
        val focus = object : Runnable {
            override fun run() {
                if (view !== owner || !isAdded || !isResumed || host.lastKeyAt != keyEpoch) return
                val count = recycler.adapter?.itemCount ?: 0
                if (count == 0) return
                val position = lastFocusedPos.coerceIn(0, count - 1)
                val child = recycler.findViewHolderForAdapterPosition(position)?.itemView
                val target = child?.findViewById<View>(R.id.clickable_item) ?: child
                if (target?.requestFocusFromTouch() == true) {
                    needsInitialMenuFocus = false
                    return
                }
                if (child == null) recycler.scrollToPosition(position)
                // Layout/window attachment may not have finished; no unbounded retries
                // or retries across a later screen or physical key event.
                if (++tries < 8) recycler.postDelayed(this, 40)
            }
        }
        if (recycler.isLaidOut && isResumed) focus.run()
        else recycler.post(focus)
    }

    private fun observeViewModel() {
        viewModel.tracks.observe(viewLifecycleOwner) { showLibrarySummary() }
        viewModel.isScanning.observe(viewLifecycleOwner) { showLibrarySummary() }
        viewModel.currentIndex.observe(viewLifecycleOwner) { refreshMiniPlayer() }
        viewModel.isPlaying.observe(viewLifecycleOwner)   { playing ->
            miniPlayer.setPlaying(playing)
            refreshMiniPlayer()
        }
        viewModel.position.observe(viewLifecycleOwner)    { pos -> miniPlayer.setPosition(pos) }
    }

    /** "12 tracks"; while the first scan runs "Looking for music…"; with none "No music found". */
    private fun showLibrarySummary() {
        val count = viewModel.tracks.value?.size ?: 0
        librarySummary.text = when {
            count > 0 -> resources.getQuantityString(R.plurals.home_track_count, count, count)
            viewModel.isScanning.value == true -> getString(R.string.home_scanning)
            else -> getString(R.string.home_no_music)
        }
    }

    private fun refreshMiniPlayer() {
        val activity = activity as? MainActivity ?: return
        miniPlayer.bind(
            track = activity.currentTrack(),
            isPlaying = viewModel.isPlaying.value == true,
            positionMs = viewModel.position.value ?: 0L
        )
    }
}

// ── Home menu adapter ─────────────────────────────────────────────────────────

class HomeMenuAdapter(
    private val items: List<HomeFragment.MenuItem>,
    private val onClick: (HomeFragment.MenuItem) -> Unit
) : RecyclerView.Adapter<HomeMenuAdapter.VH>() {

    inner class VH(view: View) : RecyclerView.ViewHolder(view) {
        val icon: ImageView  = view.findViewById(R.id.iv_menu_icon)
        val label: TextView  = view.findViewById(R.id.tv_menu_label)
        val clickable: View = view.findViewById(R.id.clickable_item) ?: view

        init {
            applyItemFocusBackground(clickable)
            clickable.setOnClickListener { items.getOrNull(bindingAdapterPosition)?.let(onClick) }
            clickable.setupDpadItem { items.getOrNull(bindingAdapterPosition)?.let(onClick) }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_home_menu, parent, false))

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        holder.label.setText(item.labelRes)
        holder.icon.setImageResource(item.iconRes)
        holder.clickable.announceAs(holder.label.text)
    }

    override fun getItemCount() = items.size
}
