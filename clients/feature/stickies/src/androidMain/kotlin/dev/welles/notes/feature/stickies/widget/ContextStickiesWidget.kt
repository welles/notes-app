package dev.welles.notes.feature.stickies.widget

import android.content.Context
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.glance.GlanceId
import androidx.glance.GlanceTheme
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.provideContent
import dev.welles.notes.core.data.ContextRepository
import dev.welles.notes.core.data.LocalSettingsDao
import dev.welles.notes.core.data.NotesContext
import dev.welles.notes.core.model.Contexts
import dev.welles.notes.core.ui.AppIntents
import dev.welles.notes.feature.stickies.R
import dev.welles.notes.feature.stickies.data.Sticky
import dev.welles.notes.feature.stickies.data.StickyRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

/**
 * All post-its of one chosen context (pinned first), independent of the active context.
 * Header and "+" switch the app to that context; a deleted context falls back to "Privat".
 */
class ContextStickiesWidget : GlanceAppWidget(), KoinComponent {
    private val repository: StickyRepository by inject()
    private val contexts: ContextRepository by inject()
    private val settings: LocalSettingsDao by inject()

    // One layout for all sizes (the list is fluid): Exact would send one copy per size.
    override val sizeMode = SizeMode.Single

    override suspend fun onDelete(context: Context, glanceId: GlanceId) =
        WidgetConfig.remove(settings, GlanceAppWidgetManager(context).getAppWidgetId(glanceId))

    @OptIn(ExperimentalCoroutinesApi::class)
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val appWidgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
        val data = combine(contexts.contexts, settings.observe(WidgetConfig.contextKey(appWidgetId))) { list, chosen ->
            list.firstOrNull { it.id == (chosen ?: Contexts.DEFAULT_ID) } ?: list.firstOrNull { it.id == Contexts.DEFAULT_ID }
        }.flatMapLatest { ctx ->
            if (ctx == null) flowOf<Pair<NotesContext?, List<Sticky>>>(null to emptyList())
            else repository.observe(ctx.id).map { ctx to it }
        }
        val backgrounds = WidgetConfig.observeBackground(settings, appWidgetId)
        // Never stay on "loading": show an empty list rather than wait forever for the first data.
        val initial = withTimeoutOrNull(5.seconds) { data.first() } ?: (null to emptyList())
        val initialBackground = withTimeoutOrNull(5.seconds) { backgrounds.first() } ?: WidgetBackground.TransparentLight
        provideContent {
            val (ctx, stickies) = data.collectAsState(initial).value
            val background by backgrounds.collectAsState(initialBackground)
            GlanceTheme {
                StickyListContent(
                    context, ctx, stickies, background, R.drawable.ic_widget_note, "Keine Post-its", showPins = true,
                    inContext = { ctx?.let { putExtra(AppIntents.EXTRA_CONTEXT, it.id) } },
                )
            }
        }
    }
}

class ContextStickiesWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ContextStickiesWidget()
}
