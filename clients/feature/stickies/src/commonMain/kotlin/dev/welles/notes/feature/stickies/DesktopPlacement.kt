package dev.welles.notes.feature.stickies

import kotlinx.coroutines.flow.StateFlow

/**
 * "Auf den Desktop legen": only available on the desktop client (registered there via Koin).
 * The menu item, the desktop mark and the desktop filter are hidden when no implementation is present.
 */
interface StickyDesktopPlacement {
    fun place(stickyId: String)

    /** Ids of the stickies that lie on the desktop now (windows of the active context). */
    val onDesktop: StateFlow<Set<String>>
}
