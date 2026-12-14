package dev.welles.notes.core.desktop

import java.awt.Toolkit
import javax.swing.Timer

/**
 * Tells a double click on the tray icon from a single one. The StatusNotifierItem protocol has no double click: the
 * panel calls `Activate` for every click (Plasma on each release, also for both clicks of a double click). So a single
 * click runs [onClick] only once [intervalMillis] has passed without a second click; a second click within that time
 * runs [onDoubleClick] instead. Clicks right after a double click (a triple click) are ignored. Call [click] on one
 * thread (the UI thread).
 */
internal class ClickDetector(
    private val intervalMillis: Long,
    private val onClick: () -> Unit,
    private val onDoubleClick: () -> Unit,
    // Monotonic: a clock set back must not keep the quiet time after a double click going.
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val schedule: (delayMillis: Long, action: () -> Unit) -> () -> Unit = ::swingTimer,
) {
    private var cancelPending: (() -> Unit)? = null
    private var quietUntil = Long.MIN_VALUE

    fun click() {
        val time = now()
        if (time < quietUntil) return
        val cancel = cancelPending
        if (cancel != null) {
            cancel()
            cancelPending = null
            quietUntil = time + intervalMillis
            onDoubleClick()
        } else {
            cancelPending = schedule(intervalMillis) {
                cancelPending = null
                onClick()
            }
        }
    }

    companion object {
        /** The desktop's double-click interval as AWT reads it from X11, else Qt's default. */
        fun systemIntervalMillis(): Long =
            runCatching { Toolkit.getDefaultToolkit().getDesktopProperty("awt.multiClickInterval") as? Int }
                .getOrNull()?.takeIf { it in 100..2000 }?.toLong() ?: 400L
    }
}

private fun swingTimer(delayMillis: Long, action: () -> Unit): () -> Unit {
    val timer = Timer(delayMillis.toInt()) { action() }.apply { isRepeats = false; start() }
    return { timer.stop() }
}
