package dev.welles.notes.ideas.widget

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import dev.welles.notes.core.data.ContextRepository
import dev.welles.notes.core.ui.AppIntents
import dev.welles.notes.core.ui.NoteColors
import dev.welles.notes.feature.ideas.SvgIcons
import dev.welles.notes.feature.ideas.data.IdeaRepository
import dev.welles.notes.ideas.MainActivity
import dev.welles.notes.ideas.R
import kotlin.math.roundToInt
import androidx.compose.runtime.collectAsState
import dev.welles.notes.core.data.LocalSettingsDao
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.koin.core.component.KoinComponent
import org.koin.core.component.get

private val ICON_SIZE = 32.dp

/** Opens the app in [contextId] with [ideaId] in the editor, or only the list. */
internal fun openIdeaIntent(context: Context, contextId: String?, ideaId: String?): Intent =
    Intent(context, MainActivity::class.java)
        .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        // Distinct per context and idea: otherwise the launcher reuses one PendingIntent for all widgets.
        .setData(Uri.parse("ideas://widget/${contextId ?: "default"}/revisit/${ideaId ?: "none"}"))
        .apply {
            contextId?.let { putExtra(AppIntents.EXTRA_CONTEXT, it) }
            ideaId?.let { putExtra(MainActivity.EXTRA_OPEN_IDEA, it) }
        }

/** "Idee von früher": the idea the server picked for the context today, with why; it opens in the editor. */
@OptIn(ExperimentalCoroutinesApi::class)
class RevisitWidget : GlanceAppWidget(), KoinComponent {
    private class State(val contextId: String?, val color: String?, val ideaId: String?, val title: String?, val reason: String?, val icon: Bitmap?)

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val appWidgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
        val iconPx = (ICON_SIZE.value * context.resources.displayMetrics.density).roundToInt()
        val none = State(null, null, null, null, null, null)
        // Collected inside the Glance session, so the widget follows changes (sync, edits here) while it is alive.
        // Without a usable database (startup error) it still opens the app, which shows the error.
        val states = runCatching {
            val repository = get<IdeaRepository>()
            combine(get<LocalSettingsDao>().observe(NewIdeaWidgetConfig.contextKey(appWidgetId)), get<ContextRepository>().contexts) { chosen, list ->
                list.firstOrNull { it.id == chosen } ?: list.firstOrNull { it.isDefault }
            }.distinctUntilChanged().flatMapLatest { shown ->
                if (shown == null) flowOf(none)
                else repository.observeRevisit(shown.id).map { pick ->
                    // A broken icon costs only the icon.
                    val icon = pick?.first?.icon?.let { svg -> withContext(Dispatchers.Default) { runCatching { SvgIcons.render(svg, iconPx) }.getOrNull() } }
                    State(shown.id, shown.color, pick?.first?.id, pick?.first?.displayTitle, pick?.second?.reason, icon)
                }
            }.catch { emit(none) }
        }.getOrElse { flowOf(none) }
        val initial = runCatching { states.first() }.getOrElse { if (it is CancellationException) throw it else none }
        provideContent {
            val state = states.collectAsState(initial).value
            GlanceTheme { Content(context, state) }
        }
    }

    @Composable
    private fun Content(context: Context, state: State) {
        val ink = GlanceTheme.colors.onSurface
        Box(
            GlanceModifier.fillMaxSize().cornerRadius(16.dp).background(GlanceTheme.colors.widgetBackground)
                .clickable(actionStartActivity(openIdeaIntent(context, state.contextId, state.ideaId))),
        ) {
            Row(GlanceModifier.fillMaxSize().padding(12.dp), verticalAlignment = Alignment.Top) {
                Box(GlanceModifier.size(ICON_SIZE), contentAlignment = Alignment.Center) {
                    if (state.icon != null) Image(ImageProvider(state.icon), null, GlanceModifier.size(ICON_SIZE))
                    else Image(
                        ImageProvider(R.drawable.ic_widget_idea), null, GlanceModifier.size(24.dp),
                        colorFilter = ColorFilter.tint(ColorProvider(NoteColors.accent(state.color))),
                    )
                }
                Column(GlanceModifier.fillMaxWidth().padding(start = 10.dp)) {
                    if (state.title != null) {
                        Text(
                            state.title, maxLines = 2,
                            style = TextStyle(fontWeight = FontWeight.Medium, fontSize = 15.sp, color = ink),
                            modifier = GlanceModifier.semantics { contentDescription = "Idee von früher: ${state.title}" },
                        )
                        state.reason?.let { Text(it, maxLines = 4, style = TextStyle(fontSize = 13.sp, color = GlanceTheme.colors.onSurfaceVariant)) }
                    } else Text("Idee von früher", maxLines = 1, style = TextStyle(fontSize = 15.sp, color = GlanceTheme.colors.onSurfaceVariant))
                }
            }
        }
    }

    companion object {
        suspend fun updateAll(context: Context) {
            runCatching { RevisitWidget().updateAll(context) }
        }
    }
}

class RevisitWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = RevisitWidget()
}
