package dev.welles.notes.core.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import dev.welles.notes.core.sync.SyncController
import dev.welles.notes.core.sync.assumes
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.koin.compose.getKoin
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer

/** Still waiting for the server's AI (a task's quick entry, a shopping category): the element breathes. */
@Composable
fun Modifier.pending(active: Boolean): Modifier {
    if (!active) return this
    val alpha by rememberInfiniteTransition(label = "pending").animateFloat(
        initialValue = 1f, targetValue = .3f,
        animationSpec = infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "pending",
    )
    return this.graphicsLayer { this.alpha = alpha }
}

/** Whether the server fills in with AI what is left open: see [serverHas]. */
@Composable
fun serverHasAi(): Boolean = serverHas("ai")

/**
 * Whether the server does [capability]: see [assumes]. Starts from the current state, so nothing that depends on it
 * flickers for a frame.
 */
@Composable
fun serverHas(capability: String): Boolean {
    val sync: SyncController? = getKoin().getOrNull()
    val flow = remember(sync, capability) { sync?.state?.map { it.assumes(capability) } ?: flowOf(true) }
    return flow.collectAsState(sync?.state?.value?.assumes(capability) ?: true).value
}
