package dev.welles.notes.core.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.welles.notes.core.data.newerDatabase
import org.koin.mp.KoinPlatformTools

/** The error screen has no navigation; sections shown there must not need it. */
private object NoNavigation : Navigator {
    override fun navigate(route: String) {}
    override fun back() {}
}

/** Shown instead of the app when it cannot start: a newer database offers the self-update, anything else the message. */
@Composable
fun StartupErrorScreen(error: Throwable, appName: String) {
    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val newer = error.newerDatabase()
            if (newer != null) {
                Text("Update nötig", style = MaterialTheme.typography.titleLarge)
                Text("Daten einer neueren Version (${newer.found} > ${newer.supported})", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                // Self-update (Android release builds), if available
                // Koin may be missing if starting it was what failed (desktop).
                val update = remember { KoinPlatformTools.defaultContext().getOrNull()?.getOrNull<AppUpdateSection>() }
                update?.Content(NoNavigation)
            } else {
                Text("$appName kann nicht starten", style = MaterialTheme.typography.titleLarge)
                Text(error.message ?: error.toString())
            }
        }
    }
}
