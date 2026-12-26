package dev.welles.notes.ideas.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.unit.dp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.action.clickable
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.unit.ColorProvider
import androidx.compose.ui.graphics.Color
import dev.welles.notes.core.data.ContextRepository
import dev.welles.notes.core.data.LocalSetting
import dev.welles.notes.core.data.LocalSettingsDao
import dev.welles.notes.core.sync.SyncObserver
import dev.welles.notes.core.sync.SyncResult
import dev.welles.notes.core.ui.AppIntents
import dev.welles.notes.core.ui.NoteColors
import dev.welles.notes.ideas.MainActivity
import dev.welles.notes.ideas.R
import kotlinx.coroutines.flow.first
import org.koin.core.component.KoinComponent
import org.koin.core.component.get

/** All widgets of the app: their per-widget context is set by [NewIdeaWidgetConfigActivity]. */
internal val WIDGET_RECEIVERS = listOf(NewIdeaWidgetReceiver::class.java, RevisitWidgetReceiver::class.java, IdeaListWidgetReceiver::class.java)

/** Per-widget context: device-local (core_local_setting), never synchronized. */
internal object NewIdeaWidgetConfig {
    fun contextKey(id: Int) = "widget.context.$id"

    suspend fun context(settings: LocalSettingsDao, id: Int): String? = settings.get(contextKey(id))
    suspend fun save(settings: LocalSettingsDao, id: Int, contextId: String) = settings.put(LocalSetting(contextKey(id), contextId))

    /** Settings of widgets that were removed. */
    suspend fun removeOrphans(settings: LocalSettingsDao, existing: Set<Int>) {
        settings.withPrefix("widget.context.")
            .filter { it.key.substringAfterLast('.').toIntOrNull()?.let { id -> id !in existing } ?: false }
            .forEach { settings.remove(it.key) }
    }
}

/** Opens the app in [contextId] with the editor for a new idea there. */
internal fun newIdeaIntent(context: Context, contextId: String?): Intent =
    Intent(context, MainActivity::class.java)
        .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        // Distinct per context: otherwise the launcher reuses one PendingIntent for all widgets.
        .setData(Uri.parse("ideas://widget/${contextId ?: "default"}/add"))
        .putExtra(MainActivity.EXTRA_ADD, true)
        .apply { contextId?.let { putExtra(AppIntents.EXTRA_CONTEXT, it) } }

/** "Neue Idee": one button in the colour of its context, opening the editor for a new idea there. */
class NewIdeaWidget : GlanceAppWidget(), KoinComponent {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val appWidgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
        // Without a usable database (startup error) the button still opens the app, which shows the error.
        val (contextId, color) = runCatching {
            val chosen = NewIdeaWidgetConfig.context(get(), appWidgetId)
            val list = get<ContextRepository>().contexts.first()
            val shown = list.firstOrNull { it.id == chosen } ?: list.firstOrNull { it.isDefault }
            shown?.id to shown?.color
        }.getOrDefault(null to null)
        val accent = NoteColors.accent(color)
        provideContent {
            Box(
                GlanceModifier.fillMaxSize().padding(4.dp).cornerRadius(16.dp).background(ColorProvider(accent))
                    .clickable(actionStartActivity(newIdeaIntent(context, contextId)))
                    .semantics { contentDescription = "Neue Idee" },
                contentAlignment = Alignment.Center,
            ) {
                Image(ImageProvider(R.drawable.ic_widget_idea), "Neue Idee", GlanceModifier.size(28.dp), colorFilter = ColorFilter.tint(ColorProvider(Color.White)))
            }
        }
    }
}

class NewIdeaWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = NewIdeaWidget()
}

/**
 * Refreshes the widgets ("Neue Idee", "Idee von früher", "Ideenliste") after a sync and when contexts (their colour)
 * or ideas change; drops settings of removed widgets.
 */
class NewIdeaWidgetUpdater(private val context: Context) : SyncObserver {
    suspend fun removeOrphanedSettings(settings: LocalSettingsDao) {
        val ids = runCatching {
            val manager = AppWidgetManager.getInstance(context)
            WIDGET_RECEIVERS.flatMap { manager.getAppWidgetIds(ComponentName(context, it)).toList() }.toSet()
        }.getOrNull() ?: return
        NewIdeaWidgetConfig.removeOrphans(settings, ids)
    }

    suspend fun updateAll() {
        runCatching { NewIdeaWidget().updateAll(context) }
        RevisitWidget.updateAll(context)
        IdeaListWidget.updateAll(context)
    }

    override suspend fun onSynced(result: SyncResult) = updateAll()
}
