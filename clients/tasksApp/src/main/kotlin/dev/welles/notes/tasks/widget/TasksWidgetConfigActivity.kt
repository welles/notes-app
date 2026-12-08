package dev.welles.notes.tasks.widget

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
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.GlanceAppWidgetManager
import dev.welles.notes.core.android.WidgetInk
import dev.welles.notes.core.data.ContextRepository
import dev.welles.notes.core.data.LocalSettingsDao
import dev.welles.notes.core.data.NotesContext
import dev.welles.notes.core.ui.NotesTheme
import dev.welles.notes.core.ui.SectionLabel
import dev.welles.notes.core.ui.contextChoices
import dev.welles.notes.feature.tasks.TaskSort
import dev.welles.notes.feature.tasks.TaskView
import dev.welles.notes.tasks.TasksApplication
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject

/** Placing or reconfiguring a widget: its context (starts with the active one), grouping and order, then "Fertig". */
class TasksWidgetConfigActivity : ComponentActivity() {
    private val contexts: ContextRepository by inject()
    private val settings: LocalSettingsDao by inject()

    @OptIn(ExperimentalLayoutApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val appWidgetId = configuredWidgetId() ?: return finish()
        // Database not usable (e.g. from a newer version): the app shows the startup error.
        if ((application as TasksApplication).startupError != null) {
            setWidgetResult(appWidgetId, ok = false)
            return finish()
        }
        // When placing, "back" cancels the placement; only "Fertig" keeps the widget.
        setWidgetResult(appWidgetId, ok = false)

        setContent {
            NotesTheme {
                // Survives rotation: the choice so far, not the stored one again.
                var loaded by rememberSaveable { mutableStateOf(false) }
                var chosen by rememberSaveable { mutableStateOf<String?>(null) }
                var group by rememberSaveable { mutableStateOf(false) }
                var today by rememberSaveable { mutableStateOf(false) }
                var sort by rememberSaveable { mutableStateOf(TaskSort.Manual.stored) }
                var ink by rememberSaveable { mutableStateOf(WidgetInk.Light.stored) }
                var list by remember { mutableStateOf<List<NotesContext>?>(null) }
                val scope = rememberCoroutineScope()
                LaunchedEffect(Unit) {
                    // Placed before the app was ever opened: "Privat" must exist to be chosen.
                    contexts.ensureDefaultContext()
                    if (!loaded) {
                        val stored = TasksWidgetConfig.get(settings, appWidgetId, WidgetInk.night(this@TasksWidgetConfigActivity))
                        chosen = stored.contextId ?: contexts.activeIdOrDefault()
                        group = stored.view.groupByPriority
                        today = stored.view.todayOnly
                        sort = stored.view.sort.stored
                        ink = stored.ink.stored
                        loaded = true
                    }
                    list = contexts.contexts.first()
                }
                fun save() = scope.launch {
                    TasksWidgetConfig.save(settings, appWidgetId, TasksWidgetConfig.Settings(chosen, TaskView(group, TaskSort.of(sort), today), WidgetInk.of(ink, night = false)))
                    // Settings are stored (a running widget session observes them); this refreshes one without a session.
                    runCatching { TasksWidget().update(this@TasksWidgetConfigActivity, GlanceAppWidgetManager(this@TasksWidgetConfigActivity).getGlanceIdBy(appWidgetId)) }
                    setWidgetResult(appWidgetId, ok = true)
                    finish()
                }
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
                        LazyColumn(
                            Modifier.weight(1f).selectableGroup(),
                            contentPadding = PaddingValues(16.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            item { Text("Aufgaben", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(bottom = 8.dp)) }
                            if (loaded) {
                                item {
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        SectionLabel("Schrift")
                                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            WidgetInk.entries.forEach { option ->
                                                FilterChip(selected = WidgetInk.of(ink, night = false) == option, onClick = { ink = option.stored }, label = { Text(option.label) })
                                            }
                                        }
                                        SectionLabel("Aufgaben")
                                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            FilterChip(selected = !today, onClick = { today = false }, label = { Text("Alle") })
                                            FilterChip(selected = today, onClick = { today = true }, label = { Text("Heute") })
                                        }
                                        SectionLabel("Nach Priorität")
                                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            FilterChip(selected = group, onClick = { group = true }, label = { Text("An") })
                                            FilterChip(selected = !group, onClick = { group = false }, label = { Text("Aus") })
                                        }
                                        SectionLabel("Reihenfolge")
                                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            TaskSort.entries.forEach { option ->
                                                FilterChip(selected = TaskSort.of(sort) == option, onClick = { sort = option.stored }, label = { Text(option.label) })
                                            }
                                        }
                                    }
                                }
                                item { SectionLabel("Kontext", Modifier.padding(top = 16.dp, bottom = 4.dp)) }
                                contextChoices(list.orEmpty(), chosen) { chosen = it }
                            }
                        }
                        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.End) {
                            Button(onClick = { save() }, enabled = list?.any { it.id == chosen } == true) { Text("Fertig") }
                        }
                    }
                }
            }
        }
    }

    /** The widget id this activity was started for, if it is one of ours (the activity is exported). */
    private fun configuredWidgetId(): Int? {
        val id = intent?.extras?.getInt(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
        if (id == AppWidgetManager.INVALID_APPWIDGET_ID) return null
        val ids = runCatching { AppWidgetManager.getInstance(this).getAppWidgetIds(ComponentName(this, TasksWidgetReceiver::class.java)) }.getOrNull()
        return id.takeIf { ids?.contains(it) == true }
    }

    private fun setWidgetResult(appWidgetId: Int, ok: Boolean) =
        setResult(if (ok) Activity.RESULT_OK else Activity.RESULT_CANCELED, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId))
}
