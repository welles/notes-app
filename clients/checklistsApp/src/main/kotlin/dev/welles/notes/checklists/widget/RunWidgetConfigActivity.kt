package dev.welles.notes.checklists.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.GlanceAppWidgetManager
import dev.welles.notes.checklists.ChecklistsApplication
import dev.welles.notes.core.android.WidgetInk
import dev.welles.notes.core.data.LocalSettingsDao
import dev.welles.notes.core.ui.NotesTheme
import dev.welles.notes.core.ui.SectionLabel
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject

/** Text colour and "Abgehakte ausblenden" of a widget: when placing it (optional) and when reconfiguring it. The run is chosen in the widget. */
class RunWidgetConfigActivity : ComponentActivity() {
    private val settings: LocalSettingsDao by inject()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val appWidgetId = configuredWidgetId() ?: return finish()
        if ((application as ChecklistsApplication).startupError != null) {
            setWidgetResult(appWidgetId)
            return finish()
        }
        // Nothing here is required: leaving with "back" keeps the widget with its current settings.
        setWidgetResult(appWidgetId)

        setContent {
            NotesTheme {
                var loaded by rememberSaveable { mutableStateOf(false) }
                var ink by rememberSaveable { mutableStateOf(WidgetInk.Light.stored) }
                var hide by rememberSaveable { mutableStateOf(false) }
                val scope = rememberCoroutineScope()
                LaunchedEffect(Unit) {
                    if (loaded) return@LaunchedEffect
                    val stored = RunWidgetConfig.get(settings, appWidgetId, WidgetInk.night(this@RunWidgetConfigActivity))
                    ink = stored.ink.stored
                    hide = stored.hideChecked
                    loaded = true
                }
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Lauf", style = MaterialTheme.typography.titleLarge)
                        if (loaded) {
                            val current = WidgetInk.of(ink, night = false)
                            SectionLabel("Schrift")
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                WidgetInk.entries.forEach { option -> FilterChip(selected = current == option, onClick = { ink = option.stored }, label = { Text(option.label) }) }
                            }
                            SectionLabel("Abgehakte")
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(selected = !hide, onClick = { hide = false }, label = { Text("Zeigen") })
                                FilterChip(selected = hide, onClick = { hide = true }, label = { Text("Ausblenden") })
                            }
                            Button(
                                onClick = {
                                    scope.launch {
                                        RunWidgetConfig.saveLook(settings, appWidgetId, current, hide)
                                        runCatching { RunWidget().update(this@RunWidgetConfigActivity, GlanceAppWidgetManager(this@RunWidgetConfigActivity).getGlanceIdBy(appWidgetId)) }
                                        setWidgetResult(appWidgetId)
                                        finish()
                                    }
                                },
                                modifier = Modifier.align(Alignment.End),
                            ) { Text("Fertig") }
                        }
                    }
                }
            }
        }
    }

    /** The widget id this activity was started for, if it is one of ours (the activity is exported). */
    private fun configuredWidgetId(): Int? {
        val id = intent?.extras?.getInt(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID) ?: AppWidgetManager.INVALID_APPWIDGET_ID
        if (id == AppWidgetManager.INVALID_APPWIDGET_ID) return null
        val ids = runCatching { AppWidgetManager.getInstance(this).getAppWidgetIds(ComponentName(this, RunWidgetReceiver::class.java)) }.getOrNull()
        return id.takeIf { ids?.contains(it) == true }
    }

    private fun setWidgetResult(appWidgetId: Int) = setResult(Activity.RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId))
}
