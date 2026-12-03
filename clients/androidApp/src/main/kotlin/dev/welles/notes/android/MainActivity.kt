package dev.welles.notes.android

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.welles.notes.app.NotesApp
import androidx.lifecycle.lifecycleScope
import dev.welles.notes.core.data.ContextRepository
import dev.welles.notes.core.ui.AppIntents
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.core.context.GlobalContext

class MainActivity : ComponentActivity() {
    private val app get() = application as NotesApplication

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        handle(intent)
        setContent {
            NotesApp(startupError = app.startupError, captureRequests = app.captureRequests, navigationRequests = app.navigationRequests)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        val capture = intent?.getBooleanExtra(EXTRA_CAPTURE, false) == true
        val open = intent?.getStringExtra(EXTRA_OPEN_STICKY)
        val context = intent?.getStringExtra(AppIntents.EXTRA_CONTEXT)
        // Widgets reuse the activity (SINGLE_TOP): the same extras must not act twice on recreation.
        intent?.removeExtra(EXTRA_CAPTURE); intent?.removeExtra(EXTRA_OPEN_STICKY); intent?.removeExtra(AppIntents.EXTRA_CONTEXT)
        lifecycleScope.launch {
            // Context widget: show (and capture into) its context. Only an existing one; Koin may be missing after a failed start.
            if (context != null) runCatching {
                val contexts = GlobalContext.get().get<ContextRepository>()
                if (contexts.contexts.first().any { it.id == context }) contexts.setActive(context)
            }
            if (capture) app.captureRequests.tryEmit(Unit)
            open?.let { app.navigationRequests.tryEmit("stickies/edit?id=$it") }
        }
    }

    companion object {
        const val EXTRA_CAPTURE = AppIntents.EXTRA_CAPTURE
        const val EXTRA_OPEN_STICKY = AppIntents.EXTRA_OPEN_STICKY
    }
}
