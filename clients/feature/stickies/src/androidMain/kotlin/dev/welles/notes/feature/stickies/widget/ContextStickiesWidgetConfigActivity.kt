package dev.welles.notes.feature.stickies.widget

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.welles.notes.core.data.ContextRepository
import dev.welles.notes.core.data.LocalSetting
import dev.welles.notes.core.data.LocalSettingsDao
import dev.welles.notes.core.data.NotesContext
import dev.welles.notes.core.ui.ColorDot
import dev.welles.notes.core.ui.NoteColors
import dev.welles.notes.core.ui.NotesTheme
import dev.welles.notes.core.ui.SectionLabel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject

/** Placing or reconfiguring the context widget: choose the context (starts with the active one) and the background, then "Fertig". */
class ContextStickiesWidgetConfigActivity : ComponentActivity() {
    private val contexts: ContextRepository by inject()
    private val settings: LocalSettingsDao by inject()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val appWidgetId = configuredWidgetId(ContextStickiesWidgetReceiver::class.java) ?: return finish()
        // When placing, "back" cancels the placement; only "Fertig" keeps the widget.
        setWidgetResult(appWidgetId, ok = false)

        setContent {
            NotesTheme {
                var list by remember { mutableStateOf<List<NotesContext>?>(null) }
                var background by rememberSaveable { mutableStateOf<WidgetBackground?>(null) }
                var chosen by rememberSaveable { mutableStateOf<String?>(null) }
                val scope = rememberCoroutineScope()
                LaunchedEffect(Unit) {
                    // Placed before the app was ever opened: "Privat" must exist to be chosen.
                    contexts.ensureDefaultContext()
                    if (chosen == null) chosen = settings.get(WidgetConfig.contextKey(appWidgetId)) ?: contexts.activeIdOrDefault()
                    if (background == null) background = WidgetConfig.background(settings, appWidgetId)
                    list = contexts.contexts.first()
                }
                fun save() = scope.launch {
                    chosen?.let { settings.put(LocalSetting(WidgetConfig.contextKey(appWidgetId), it)) }
                    background?.let { WidgetConfig.setBackground(settings, appWidgetId, it) }
                    finishConfiguration(appWidgetId, ContextStickiesWidget())
                }
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
                        LazyColumn(
                            Modifier.weight(1f).selectableGroup(),
                            contentPadding = PaddingValues(16.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            item { Text("Kontext", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(bottom = 8.dp)) }
                            background?.let { current -> item { WidgetBackgroundChoice(current) { background = it } } }
                            item { SectionLabel("Kontext", Modifier.padding(top = 16.dp, bottom = 4.dp)) }
                            items(list.orEmpty(), key = { it.id }) { c ->
                                val selected = c.id == chosen
                                Row(
                                    Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(MaterialTheme.shapes.medium)
                                        .selectable(selected, role = Role.RadioButton) { chosen = c.id }.padding(horizontal = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    ColorDot(NoteColors.accent(c.color), size = 16)
                                    Spacer(Modifier.width(16.dp))
                                    Text(c.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                    if (selected) Icon(Icons.Filled.Check, "gewählt", tint = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.End) {
                            Button(onClick = { save() }, enabled = background != null && list?.any { it.id == chosen } == true) { Text("Fertig") }
                        }
                    }
                }
            }
        }
    }
}
