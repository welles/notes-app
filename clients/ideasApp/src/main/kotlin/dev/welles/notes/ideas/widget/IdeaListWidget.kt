package dev.welles.notes.ideas.widget

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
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
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import dev.welles.notes.core.data.ContextRepository
import dev.welles.notes.core.data.LocalSettingsDao
import dev.welles.notes.core.ui.NoteColors
import dev.welles.notes.feature.ideas.SvgIcons
import dev.welles.notes.feature.ideas.data.IdeaRepository
import dev.welles.notes.feature.ideas.data.shuffledBy
import dev.welles.notes.ideas.R
import java.time.LocalDate
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import org.koin.core.component.KoinComponent
import org.koin.core.component.get

/** The whole list travels to the launcher in one RemoteViews transaction: bounded, the rest as "+N". */
private const val MAX_IDEAS = 40

/** Enough for one line; the transaction does not carry a whole untitled idea. */
private const val MAX_TITLE_CHARS = 120

private val ICON_SIZE = 20.dp

/** "Ideenliste": the living ideas of the context in a random order, another one every day; a tap opens the idea. */
@OptIn(ExperimentalCoroutinesApi::class)
class IdeaListWidget : GlanceAppWidget(), KoinComponent {
    /** What the widget shows of the ideas, comparable; [Entry.icon] is the SVG. */
    private data class Entry(val id: String, val title: String, val icon: String?)
    private data class Shown(val entries: List<Entry>, val more: Int)

    private class Line(val id: String, val title: String, val icon: Bitmap?)
    private class State(val contextId: String?, val color: String?, val lines: List<Line>, val more: Int)

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val appWidgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
        val iconPx = (ICON_SIZE.value * context.resources.displayMetrics.density).roundToInt()
        today.value = LocalDate.now()
        NewDayReceiver.schedule(context)
        val none = State(null, null, emptyList(), 0)
        // Collected inside the Glance session, so the widget follows changes (sync, edits here) while it is alive.
        // Without a usable database (startup error) it still opens the app, which shows the error.
        val states = runCatching {
            val repository = get<IdeaRepository>()
            combine(get<LocalSettingsDao>().observe(NewIdeaWidgetConfig.contextKey(appWidgetId)), get<ContextRepository>().contexts) { chosen, list ->
                list.firstOrNull { it.id == chosen } ?: list.firstOrNull { it.isDefault }
            }.distinctUntilChanged().flatMapLatest { shown ->
                if (shown == null) flowOf(none)
                else combine(repository.observeLiving(shown.id), today) { ideas, day ->
                    val listed = ideas.shuffledBy(day.toString()).take(MAX_IDEAS)
                    Shown(listed.map { Entry(it.id, it.displayTitle.take(MAX_TITLE_CHARS), it.icon) }, ideas.size - listed.size)
                    // Typing in an idea's text changes nothing here: no new icons and no new list for the launcher.
                }.distinctUntilChanged().map { (entries, more) ->
                    val lines = entries.map { entry ->
                        // A broken icon costs only the icon. Shared memory: the launcher gets a handle instead of the pixels.
                        Line(entry.id, entry.title, entry.icon?.let { svg -> runCatching { SvgIcons.render(svg, iconPx)?.asShared() }.getOrNull() })
                    }
                    State(shown.id, shown.color, lines, more)
                }.flowOn(Dispatchers.Default)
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
        val openApp = actionStartActivity(openIdeaIntent(context, state.contextId, null))
        val variant = GlanceTheme.colors.onSurfaceVariant
        Box(
            GlanceModifier.fillMaxSize().cornerRadius(16.dp).background(GlanceTheme.colors.widgetBackground).padding(horizontal = 6.dp, vertical = 8.dp),
        ) {
            if (state.lines.isEmpty()) Box(GlanceModifier.fillMaxSize().clickable(openApp), contentAlignment = Alignment.Center) {
                Text("Keine Ideen", style = TextStyle(fontSize = 15.sp, color = variant))
            } else LazyColumn(GlanceModifier.fillMaxSize()) {
                items(state.lines, itemId = { it.id.hashCode().toLong() }) { line ->
                    Row(
                        GlanceModifier.fillMaxWidth().height(40.dp).padding(horizontal = 6.dp)
                            .clickable(actionStartActivity(openIdeaIntent(context, state.contextId, line.id))),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (line.icon != null) Image(ImageProvider(line.icon), null, GlanceModifier.size(ICON_SIZE))
                        else Image(
                            ImageProvider(R.drawable.ic_widget_idea), null, GlanceModifier.size(ICON_SIZE),
                            colorFilter = ColorFilter.tint(ColorProvider(NoteColors.accent(state.color))),
                        )
                        Spacer(GlanceModifier.width(10.dp))
                        Text(line.title, maxLines = 1, style = TextStyle(fontSize = 15.sp, color = GlanceTheme.colors.onSurface), modifier = GlanceModifier.defaultWeight())
                    }
                }
                if (state.more > 0) item {
                    Box(GlanceModifier.fillMaxWidth().padding(vertical = 8.dp).clickable(openApp), contentAlignment = Alignment.Center) {
                        Text("+${state.more}", style = TextStyle(fontWeight = FontWeight.Medium, color = variant))
                    }
                }
            }
        }
    }

    companion object {
        /** The day whose order is shown; a flow, so a widget session that is alive when the day turns follows too. */
        private val today = MutableStateFlow(LocalDate.now())

        suspend fun updateAll(context: Context) {
            today.value = LocalDate.now()
            runCatching { IdeaListWidget().updateAll(context) }
        }
    }
}

/** Name in the manifest and the launcher's widget list: keep it. */
class IdeaListWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = IdeaListWidget()
}
