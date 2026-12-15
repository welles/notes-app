package dev.welles.notes.feature.stickies.widget

import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.StickyNote2
import androidx.compose.material3.Icon
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.welles.notes.core.data.ContextRepository
import dev.welles.notes.core.data.LocalSettingsDao
import dev.welles.notes.core.ui.NoteColors
import dev.welles.notes.core.ui.NotesTheme
import dev.welles.notes.feature.stickies.data.Sticky
import dev.welles.notes.feature.stickies.data.StickyRepository
import dev.welles.notes.feature.stickies.data.preview
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject

/**
 * Shown when placing (or reconfiguring) a single sticky widget: choose the sticky (from the active context) and the
 * ink of what it shows on the wallpaper while it has no sticky to show (deleted, other context).
 */
class SingleStickyWidgetConfigActivity : ComponentActivity() {
    private val repository: StickyRepository by inject()
    private val contexts: ContextRepository by inject()
    private val settings: LocalSettingsDao by inject()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val appWidgetId = configuredWidgetId(SingleStickyWidgetReceiver::class.java) ?: return finish()
        // When placing, a sticky must be chosen; "back" cancels the placement.
        setWidgetResult(appWidgetId, ok = false)

        setContent {
            NotesTheme {
                var stickies by remember { mutableStateOf<List<Sticky>?>(null) }
                // Choose first, then "Fertig". Starts with the sticky shown so far (reconfiguring).
                var chosen by rememberSaveable { mutableStateOf<String?>(null) }
                // The sticky shown so far may be in another context (not in the list): keeping it is allowed.
                var stored by remember { mutableStateOf<String?>(null) }
                // Stored only once chosen (or chosen before): without a choice the widget follows dark mode.
                var background by rememberSaveable { mutableStateOf<WidgetBackground?>(null) }
                var systemBackground by remember { mutableStateOf<WidgetBackground?>(null) }
                val scope = rememberCoroutineScope()
                LaunchedEffect(Unit) {
                    stored = settings.get(WidgetConfig.key(appWidgetId))
                    if (chosen == null) chosen = stored
                    if (background == null) background = WidgetConfig.chosenBackground(settings, appWidgetId)
                    val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
                    systemBackground = if (night) WidgetBackground.TransparentLight else WidgetBackground.TransparentDark
                    stickies = repository.observe(contexts.activeIdOrDefault()).first()
                }
                fun save() = scope.launch {
                    chosen?.let { saveWidgetSticky(settings, appWidgetId, it) }
                    background?.let { WidgetConfig.setBackground(settings, appWidgetId, it) }
                    finishConfiguration(appWidgetId, SingleStickyWidget())
                }
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
                        LazyColumn(
                            Modifier.weight(1f),
                            contentPadding = PaddingValues(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            item { Text("Sticky", style = MaterialTheme.typography.titleLarge) }
                            (background ?: systemBackground)?.let { current -> item { WidgetBackgroundChoice(current) { background = it } } }
                            if (stickies?.isEmpty() == true) item {
                                Icon(Icons.Outlined.StickyNote2, "Keine Stickies", tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.fillMaxWidth().padding(24.dp).size(40.dp))
                            }
                            items(stickies.orEmpty(), key = { it.id }) { s ->
                                val selected = s.id == chosen
                                Card(
                                    colors = CardDefaults.cardColors(containerColor = NoteColors.background(s.color), contentColor = NoteColors.text),
                                    border = if (selected) BorderStroke(3.dp, MaterialTheme.colorScheme.primary) else null,
                                    modifier = Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton) { chosen = s.id },
                                ) {
                                    Row(Modifier.padding(12.dp)) {
                                        Column(Modifier.weight(1f)) {
                                            val (heading, body) = s.preview()
                                            heading?.let { Text(it, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                                            if (body.isNotEmpty()) Text(body, maxLines = 4, overflow = TextOverflow.Ellipsis)
                                        }
                                        if (selected) Icon(Icons.Filled.CheckCircle, "gewählt", tint = NoteColors.text)
                                    }
                                }
                            }
                        }
                        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.End) {
                            Button(onClick = { save() }, enabled = chosen != null && (chosen == stored || stickies?.any { it.id == chosen } != false)) { Text("Fertig") }
                        }
                    }
                }
            }
        }
    }
}
