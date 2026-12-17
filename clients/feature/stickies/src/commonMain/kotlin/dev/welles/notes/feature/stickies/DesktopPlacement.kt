package dev.welles.notes.feature.stickies

import kotlinx.coroutines.flow.StateFlow

/**
 * "Auf den Desktop legen": only available on the desktop client (registered there via Koin).
 * The menu item, the desktop mark and the desktop filter are hidden when no implementation is present.
 */
interface StickyDesktopPlacement {
    fun place(stickyId: String)

    /**
     * "Auf diesen Bildschirm holen": moves the sticky's desktop window to the middle of the screen under the mouse
     * pointer and raises it (a window lost off-screen, e.g. after unplugging a monitor). Its layer stays: one on the
     * "Auf dem Desktop" layer is still kept below normal windows by the window manager.
     */
    fun rescue(stickyId: String)

    /** Ids of the stickies that lie on the desktop now (windows of the active context). */
    val onDesktop: StateFlow<Set<String>>
}
