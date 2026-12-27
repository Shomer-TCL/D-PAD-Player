package com.example.dpadplayer

import android.app.Application
import androidx.preference.PreferenceManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class DPadApplication : Application() {
    // Application-level coroutine scope for background work that should survive
    // UI/ViewModel lifecycles (cancellation only when the process is terminated).
    val applicationScope: CoroutineScope by lazy {
        CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    override fun onCreate() {
        super.onCreate()
        // TCL's soft-key strip (MenuBar) is kept out of every window: built for that phone only.
        TclMenuBar.install(this)
        // Before the first window, so that it opens in the chosen look.
        SettingsFragment.applyTheme(
            SettingsFragment.savedTheme(PreferenceManager.getDefaultSharedPreferences(this)))
        // Use the application scope for MediaStoreScanner background writes so
        // cached album data persists independently of UI lifecycles.
        MediaStoreScanner.scope = applicationScope
    }
}
