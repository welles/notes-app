package dev.welles.notes.shopping.widget

import dev.welles.notes.core.android.WidgetInk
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.GlanceAppWidgetManager
import dev.welles.notes.core.data.LocalSettingsDao
import dev.welles.notes.core.ui.NotesTheme
import dev.welles.notes.core.ui.SectionLabel
import dev.welles.notes.feature.shopping.ShoppingList
import dev.welles.notes.feature.shopping.data.ShoppingRepository
import dev.welles.notes.shopping.ShoppingApplication
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject

/** Text colour, shop and category headings of a widget: when placing it (optional) and when reconfiguring it. */
class ShoppingWidgetConfigActivity : ComponentActivity() {
    private val settings: LocalSettingsDao by inject()
    private val repository: ShoppingRepository by inject()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val appWidgetId = configuredWidgetId() ?: return finish()
        // Database not usable (e.g. from a newer version): keep the widget as it is; the app shows the startup error.
        if ((application as ShoppingApplication).startupError != null) {
            setWidgetResult(appWidgetId)
            return finish()
        }
        // Nothing here is required: leaving with "back" keeps the widget with its current settings.
        setWidgetResult(appWidgetId)

        setContent {
            NotesTheme {
                // Survives rotation: the choice so far, not the stored one again.
                var loaded by rememberSaveable { mutableStateOf(false) }
                var ink by rememberSaveable { mutableStateOf(WidgetInk.Light.stored) }
                var store by rememberSaveable { mutableStateOf<String?>(null) }
                var categories by rememberSaveable { mutableStateOf(true) }
                val stores by repository.stores.collectAsState(null)
                val scope = rememberCoroutineScope()
                LaunchedEffect(Unit) {
                    if (loaded) return@LaunchedEffect
                    val stored = ShoppingWidgetConfig.get(settings, appWidgetId, WidgetInk.night(this@ShoppingWidgetConfigActivity))
                    ink = stored.ink.stored
                    store = stored.store
                    categories = stored.categories
                    loaded = true
                }
                Surface(Modifier.fillMaxSize()) {
                    Column(
                        Modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text("Einkauf", style = MaterialTheme.typography.titleLarge)
                        val shops = stores
                        if (loaded && shops != null) {
                            // A shop deleted meanwhile counts as all, as in the widget.
                            val current = ShoppingWidgetConfig.Settings(WidgetInk.of(ink, night = false), ShoppingList.selected(store, shops), categories)
                            SectionLabel("Schrift")
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                WidgetInk.entries.forEach { option ->
                                    FilterChip(selected = current.ink == option, onClick = { ink = option.stored }, label = { Text(option.label) })
                                }
                            }
                            SectionLabel("Kategorien")
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(selected = categories, onClick = { categories = true }, label = { Text("An") })
                                FilterChip(selected = !categories, onClick = { categories = false }, label = { Text("Aus") })
                            }
                            if (shops.isNotEmpty()) {
                                SectionLabel("Laden")
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilterChip(selected = current.store == null, onClick = { store = null }, label = { Text("Alle") })
                                    shops.forEach { s ->
                                        FilterChip(selected = current.store == s.id, onClick = { store = s.id }, label = { Text(s.name) })
                                    }
                                }
                            }
                            Button(
                                onClick = {
                                    scope.launch {
                                        ShoppingWidgetConfig.save(settings, appWidgetId, current)
                                        runCatching { ShoppingWidget().update(this@ShoppingWidgetConfigActivity, GlanceAppWidgetManager(this@ShoppingWidgetConfigActivity).getGlanceIdBy(appWidgetId)) }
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
        val id = intent?.extras?.getInt(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
        if (id == AppWidgetManager.INVALID_APPWIDGET_ID) return null
        val ids = runCatching { AppWidgetManager.getInstance(this).getAppWidgetIds(ComponentName(this, ShoppingWidgetReceiver::class.java)) }.getOrNull()
        return id.takeIf { ids?.contains(it) == true }
    }

    private fun setWidgetResult(appWidgetId: Int) =
        setResult(Activity.RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId))
}
