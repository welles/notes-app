package dev.welles.notes.ideas.widget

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
import dev.welles.notes.core.data.ContextRepository
import dev.welles.notes.core.data.LocalSettingsDao
import dev.welles.notes.core.data.NotesContext
import dev.welles.notes.core.ui.NotesTheme
import dev.welles.notes.core.ui.contextChoices
import dev.welles.notes.ideas.IdeasApplication
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject

/** Placing or reconfiguring a "Neue Idee" widget: its context (starts with the active one), then "Fertig". */
class NewIdeaWidgetConfigActivity : ComponentActivity() {
    private val contexts: ContextRepository by inject()
    private val settings: LocalSettingsDao by inject()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val appWidgetId = configuredWidgetId() ?: return finish()
        if ((application as IdeasApplication).startupError != null) {
            setWidgetResult(appWidgetId, ok = false)
            return finish()
        }
        // When placing, "back" cancels the placement; only "Fertig" keeps the widget.
        setWidgetResult(appWidgetId, ok = false)

        setContent {
            NotesTheme {
                var chosen by rememberSaveable { mutableStateOf<String?>(null) }
                var list by remember { mutableStateOf<List<NotesContext>?>(null) }
                val scope = rememberCoroutineScope()
                LaunchedEffect(Unit) {
                    // Placed before the app was ever opened: "Privat" must exist to be chosen.
                    contexts.ensureDefaultContext()
                    if (chosen == null) chosen = NewIdeaWidgetConfig.context(settings, appWidgetId) ?: contexts.activeIdOrDefault()
                    list = contexts.contexts.first()
                }
                fun save() = scope.launch {
                    chosen?.let { NewIdeaWidgetConfig.save(settings, appWidgetId, it) }
                    runCatching { NewIdeaWidget().update(this@NewIdeaWidgetConfigActivity, GlanceAppWidgetManager(this@NewIdeaWidgetConfigActivity).getGlanceIdBy(appWidgetId)) }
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
                            item { Text("Neue Idee in …", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(bottom = 8.dp)) }
                            contextChoices(list.orEmpty(), chosen) { chosen = it }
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
        val ids = runCatching { AppWidgetManager.getInstance(this).getAppWidgetIds(ComponentName(this, NewIdeaWidgetReceiver::class.java)) }.getOrNull()
        return id.takeIf { ids?.contains(it) == true }
    }

    private fun setWidgetResult(appWidgetId: Int, ok: Boolean) =
        setResult(if (ok) Activity.RESULT_OK else Activity.RESULT_CANCELED, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId))
}
