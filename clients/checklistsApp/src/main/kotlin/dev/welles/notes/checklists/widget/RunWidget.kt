package dev.welles.notes.checklists.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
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
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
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
import androidx.glance.text.TextDecoration
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import dev.welles.notes.checklists.ChecklistsApplication
import dev.welles.notes.checklists.MainActivity
import dev.welles.notes.checklists.R
import dev.welles.notes.checklists.SyncWorker
import dev.welles.notes.core.android.PeriodicSyncWorker
import dev.welles.notes.core.android.WidgetInk
import dev.welles.notes.core.data.ContextRepository
import dev.welles.notes.core.data.LocalSetting
import dev.welles.notes.core.data.LocalSettingsDao
import dev.welles.notes.core.sync.SyncController
import dev.welles.notes.core.sync.SyncObserver
import dev.welles.notes.core.sync.SyncResult
import dev.welles.notes.feature.checklists.SvgIcons
import dev.welles.notes.feature.checklists.data.ChecklistRepository
import dev.welles.notes.feature.checklists.data.ChecklistStates
import dev.welles.notes.feature.checklists.data.Item
import dev.welles.notes.feature.checklists.data.RunSummary
import dev.welles.notes.feature.checklists.data.RunTree
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.delay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.koin.core.component.KoinComponent
import org.koin.core.component.get
import org.koin.core.component.inject

/** The whole list travels to the launcher in one RemoteViews transaction: bounded, the rest as "+N". */
private const val MAX_ITEMS = 40

private val ICON_SIZE = 20.dp
private val ROW_HEIGHT = 36.dp

/** Per-widget settings: device-local (core_local_setting), never synchronized. */
internal object RunWidgetConfig {
    private const val PREFIX = "widget."
    fun inkKey(id: Int) = "${PREFIX}ink.$id"
    fun runKey(id: Int) = "${PREFIX}run.$id"
    fun hideKey(id: Int) = "${PREFIX}hide.$id"

    /** [run]: the run chosen in the widget (null = choose one); [hideChecked]: "Abgehakte ausblenden". */
    data class Settings(val ink: WidgetInk, val run: String?, val hideChecked: Boolean)

    fun observe(settings: LocalSettingsDao, id: Int, night: Boolean): Flow<Settings> =
        combine(settings.observe(inkKey(id)), settings.observe(runKey(id)), settings.observe(hideKey(id))) { ink, run, hide ->
            Settings(WidgetInk.of(ink, night), run, hide == "1")
        }.distinctUntilChanged()

    suspend fun get(settings: LocalSettingsDao, id: Int, night: Boolean) =
        Settings(WidgetInk.of(settings.get(inkKey(id)), night), settings.get(runKey(id)), settings.get(hideKey(id)) == "1")

    /** Look (text colour, hiding), from the configuration screen; the run is chosen in the widget. */
    suspend fun saveLook(settings: LocalSettingsDao, id: Int, ink: WidgetInk, hideChecked: Boolean) {
        settings.put(LocalSetting(inkKey(id), ink.stored))
        if (hideChecked) settings.put(LocalSetting(hideKey(id), "1")) else settings.remove(hideKey(id))
    }

    suspend fun setRun(settings: LocalSettingsDao, id: Int, run: String?) =
        if (run == null) settings.remove(runKey(id)) else settings.put(LocalSetting(runKey(id), run))

    suspend fun remove(settings: LocalSettingsDao, id: Int) {
        settings.remove(inkKey(id))
        settings.remove(runKey(id))
        settings.remove(hideKey(id))
    }

    /** Settings of widgets that no longer exist. */
    suspend fun removeOrphans(settings: LocalSettingsDao, existing: Set<Int>) {
        settings.withPrefix(PREFIX)
            .filter { it.key.substringAfterLast('.').toIntOrNull()?.let { id -> id !in existing } ?: false }
            .forEach { settings.remove(it.key) }
    }
}

internal fun appIntent(context: Context, run: String? = null): Intent =
    Intent(context, MainActivity::class.java)
        .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .apply { if (run != null) putExtra(MainActivity.EXTRA_OPEN_RUN, run) }

/**
 * A run on the home screen to tick off: tapping a point marks it done, tapping it again opens it. Without a run (none
 * chosen yet, or the chosen one was closed) the widget lists the open runs of the app's active context to pick one;
 * the pick stays, also when the app switches contexts. "Nicht zutreffend" and adding happen in the app (the title opens
 * the run there).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RunWidget : GlanceAppWidget(), KoinComponent {
    private val repository: ChecklistRepository by inject()
    private val settings: LocalSettingsDao by inject()
    private val contexts: ContextRepository by inject()

    override val sizeMode = SizeMode.Single

    override suspend fun onDelete(context: Context, glanceId: GlanceId) =
        RunWidgetConfig.remove(settings, GlanceAppWidgetManager(context).getAppWidgetId(glanceId))

    internal sealed interface State {
        val ink: WidgetInk

        /** Choose a run: the open runs of the active context. */
        data class Pick(override val ink: WidgetInk, val runs: List<RunSummary>, val icons: Map<String, Bitmap>) : State

        /** [rows]: section headings and points as shown (hidden ones left out), [icons]: by text, as bitmaps. */
        data class Show(override val ink: WidgetInk, val tree: RunTree, val rows: List<WidgetRow>, val more: Int, val runIcon: Bitmap?, val icons: Map<String, Bitmap>) : State
    }

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val appWidgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
        val iconPx = (ICON_SIZE.value * context.resources.displayMetrics.density).roundToInt()
        fun render(svg: String?) = svg?.let { SvgIcons.render(it, iconPx)?.asShared() }
        val config = combine(RunWidgetConfig.observe(settings, appWidgetId, WidgetInk.night(context)), WidgetTicks.lingering) { c, l -> c to l }
        val states: Flow<State> = config.flatMapLatest { (config, lingering) ->
            val tree = config.run?.let { repository.runTree(it) } ?: flowOf(null)
            tree.flatMapLatest { t ->
                if (t != null) flowOf(show(config, t, lingering, ::render))
                // Before a context was ever chosen (app not opened yet): the default one, so the widget never stays loading.
                else contexts.active.map { it?.id ?: contexts.defaultId }.distinctUntilChanged().flatMapLatest { repository.overview(it) }.map { o ->
                    State.Pick(config.ink, o.runs, withContext(Dispatchers.Default) { o.runs.mapNotNull { r -> render(r.run.icon)?.let { r.run.id to it } }.toMap() })
                }
            }
        }
        val initial = states.first()
        provideContent {
            val state = states.collectAsState(initial).value
            GlanceTheme { Content(context, appWidgetId, state) }
        }
    }

    private suspend fun show(config: RunWidgetConfig.Settings, tree: RunTree, lingering: Set<String>, render: (String?) -> Bitmap?): State.Show {
        val rows = buildList {
            var count = 0
            for (group in tree.groups) {
                val items = group.items.filter { !config.hideChecked || !it.checked || it.id in lingering }
                if (items.isEmpty() || count >= MAX_ITEMS) continue
                group.section?.let { add(WidgetRow.Heading(it.id, it.title, "${group.checked}/${group.items.size}")) }
                for (item in items) {
                    if (count >= MAX_ITEMS) break
                    add(WidgetRow.Point(item))
                    count++
                }
            }
        }
        val shown = rows.filterIsInstance<WidgetRow.Point>()
        val total = tree.groups.sumOf { g -> g.items.count { !config.hideChecked || !it.checked || it.id in lingering } }
        return withContext(Dispatchers.Default) {
            State.Show(
                config.ink, tree, rows, total - shown.size, render(tree.run.icon),
                shown.mapNotNull { p -> render(tree.icons.of(p.item.title))?.let { p.item.title to it } }.toMap(),
            )
        }
    }

    @Composable
    private fun Content(context: Context, appWidgetId: Int, state: State) {
        val ink = ColorProvider(state.ink.color)
        val inkVariant = ColorProvider(state.ink.variant)
        Column(GlanceModifier.fillMaxSize().padding(8.dp)) {
            when (state) {
                is State.Pick -> {
                    Text(
                        "Lauf wählen", style = TextStyle(fontWeight = FontWeight.Medium, fontSize = 15.sp, color = ink), maxLines = 1,
                        modifier = GlanceModifier.fillMaxWidth().padding(start = 6.dp, bottom = 6.dp).clickable(actionStartActivity(appIntent(context))),
                    )
                    if (state.runs.isEmpty()) Box(GlanceModifier.fillMaxSize().clickable(actionStartActivity(appIntent(context))), contentAlignment = Alignment.Center) {
                        Text("Keine offenen Läufe", style = TextStyle(color = inkVariant))
                    } else LazyColumn {
                        items(state.runs, itemId = { it.run.id.hashCode().toLong() }) { r ->
                            Row(
                                GlanceModifier.fillMaxWidth().height(40.dp).padding(horizontal = 6.dp)
                                    .clickable(actionRunCallback<PickRunAction>(actionParametersOf(PickRunAction.WidgetId to appWidgetId, PickRunAction.RunId to r.run.id))),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Symbol(state.icons[r.run.id])
                                Spacer(GlanceModifier.width(8.dp))
                                Text(r.run.title, style = TextStyle(fontSize = 15.sp, color = ink), maxLines = 1, modifier = GlanceModifier.defaultWeight())
                                Text("${r.checked}/${r.total}", style = TextStyle(fontSize = 13.sp, color = inkVariant), maxLines = 1)
                            }
                        }
                    }
                }
                is State.Show -> {
                    val open = actionStartActivity(appIntent(context, state.tree.run.id))
                    Row(GlanceModifier.fillMaxWidth().padding(start = 6.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Row(GlanceModifier.defaultWeight().clickable(open), verticalAlignment = Alignment.CenterVertically) {
                            state.runIcon?.let { Image(ImageProvider(it), null, GlanceModifier.size(ICON_SIZE)); Spacer(GlanceModifier.width(8.dp)) }
                            Text(state.tree.run.title, style = TextStyle(fontWeight = FontWeight.Medium, fontSize = 15.sp, color = ink), maxLines = 1, modifier = GlanceModifier.defaultWeight())
                            Text("${state.tree.checked}/${state.tree.total}", style = TextStyle(fontSize = 13.sp, color = inkVariant), maxLines = 1)
                        }
                        Box(
                            GlanceModifier.size(40.dp).clickable(actionRunCallback<PickRunAction>(actionParametersOf(PickRunAction.WidgetId to appWidgetId))),
                            contentAlignment = Alignment.Center,
                        ) {
                            Image(ImageProvider(R.drawable.ic_widget_swap), "Anderen Lauf wählen", GlanceModifier.size(20.dp), colorFilter = ColorFilter.tint(inkVariant))
                        }
                    }
                    if (state.rows.isEmpty()) Box(GlanceModifier.fillMaxSize().clickable(open), contentAlignment = Alignment.Center) {
                        Text(if (state.tree.total == 0) "Keine Punkte" else "Alles abgehakt", style = TextStyle(color = inkVariant))
                    } else LazyColumn {
                        items(state.rows, itemId = { it.key }) { row ->
                            when (row) {
                                is WidgetRow.Heading -> Row(GlanceModifier.fillMaxWidth().padding(start = 6.dp, top = 8.dp, bottom = 2.dp, end = 6.dp)) {
                                    Text(row.title, style = TextStyle(fontWeight = FontWeight.Medium, fontSize = 12.sp, color = inkVariant), maxLines = 1, modifier = GlanceModifier.defaultWeight())
                                    Text(row.count, style = TextStyle(fontSize = 12.sp, color = inkVariant), maxLines = 1)
                                }
                                is WidgetRow.Point -> PointRow(row.item, state.icons[row.item.title], ink, inkVariant)
                            }
                        }
                        if (state.more > 0) item {
                            Box(GlanceModifier.fillMaxWidth().padding(vertical = 8.dp).clickable(open), contentAlignment = Alignment.Center) {
                                Text("+${state.more}", style = TextStyle(fontWeight = FontWeight.Medium, color = inkVariant))
                            }
                        }
                    }
                }
            }
        }
    }
}

/** One line of the widget's list, ids stable across updates. */
internal sealed class WidgetRow {
    abstract val key: Long

    data class Heading(val id: String, val title: String, val count: String) : WidgetRow() {
        override val key get() = "h-$id".hashCode().toLong()
    }

    data class Point(val item: Item) : WidgetRow() {
        override val key get() = item.id.hashCode().toLong()
    }
}

@Composable
private fun Symbol(icon: Bitmap?) {
    if (icon != null) Image(ImageProvider(icon), null, GlanceModifier.size(ICON_SIZE)) else Spacer(GlanceModifier.size(ICON_SIZE))
}

@Composable
private fun PointRow(item: Item, icon: Bitmap?, ink: ColorProvider, inkVariant: ColorProvider) {
    val state = ChecklistStates.known(item.state)
    val style = TextStyle(
        fontSize = 15.sp, color = if (state == null) ink else inkVariant,
        textDecoration = if (state == ChecklistStates.DONE) TextDecoration.LineThrough else null,
    )
    Row(
        GlanceModifier.fillMaxWidth().height(ROW_HEIGHT).padding(horizontal = 6.dp)
            .clickable(actionRunCallback<TickAction>(actionParametersOf(TickAction.ItemId to item.id, TickAction.Done to (state == null)))),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(
            ImageProvider(
                when (state) {
                    ChecklistStates.DONE -> R.drawable.ic_widget_checked
                    ChecklistStates.SKIPPED -> R.drawable.ic_widget_skipped
                    else -> R.drawable.ic_widget_unchecked
                },
            ),
            if (state == null) "Abhaken" else "Wieder offen",
            GlanceModifier.size(20.dp),
            colorFilter = ColorFilter.tint(inkVariant),
        )
        Spacer(GlanceModifier.width(10.dp))
        Symbol(icon)
        Spacer(GlanceModifier.width(6.dp))
        Text(item.title, style = style, maxLines = 1, modifier = GlanceModifier.defaultWeight())
    }
}

/** A tap on a point: done, or open again (also after "nicht zutreffend"), without opening the app; sent right away. */
class TickAction : ActionCallback, KoinComponent {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val id = parameters[ItemId] ?: return
        val repository = get<ChecklistRepository>()
        val current = repository.item(id) ?: return
        // What the row showed decides (open → done, else open again), not what is stored now: a tick that arrived by
        // sync before the widget was redrawn is not undone by a tap meant to tick it.
        val done = parameters[Done] ?: (ChecklistStates.known(current.state) == null)
        // Ticked while this widget hides ticked ones: still shown struck through for a moment, so a mis-tap can be taken back.
        val hides = runCatching { RunWidgetConfig.get(get(), GlanceAppWidgetManager(context).getAppWidgetId(glanceId), false).hideChecked }.getOrDefault(false)
        val token = if (done && hides) WidgetTicks.keep(id) else null.also { WidgetTicks.release(id) }
        repository.setState(id, if (done) ChecklistStates.DONE else null)
        runCatching { RunWidget().update(context, glanceId) }
        runCatching { PeriodicSyncWorker.syncSoon(context, SyncWorker::class.java, ChecklistsApplication.SYNC_WORK_NAME) }
            .onFailure { get<SyncController>().requestSync() }
        // Not awaited here: the launcher delivers the next tap only once this returns.
        if (token != null) WidgetTicks.releaseLater(context.applicationContext, glanceId, id, token)
    }

    companion object {
        val ItemId = ActionParameters.Key<String>("itemId")
        val Done = ActionParameters.Key<Boolean>("done")
    }
}

/**
 * Points ticked in a widget a moment ago ([LINGER]): still shown, struck through, while the widget hides ticked ones.
 * In memory only: if the process dies during those seconds, the point stays shown until the next redraw (a sync or
 * a change), which is rare (the widget session keeps the process alive) and harmless.
 */
internal object WidgetTicks {
    val LINGER = 4.seconds
    private val kept = MutableStateFlow<Map<String, Long>>(emptyMap())
    private var next = 0L

    val lingering: Flow<Set<String>> = kept.map { it.keys }.distinctUntilChanged()

    @Synchronized fun keep(id: String): Long = (++next).also { t -> kept.update { it + (id to t) } }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** After [LINGER], lets [id] go (unless ticked again meanwhile) and redraws the widget; outside the tap's callback. */
    fun releaseLater(context: Context, glanceId: GlanceId, id: String, token: Long) {
        scope.launch {
            delay(LINGER)
            if (release(id, token)) runCatching { RunWidget().update(context, glanceId) }
        }
    }

    /** Lets [id] go, if [token] is still the tick that keeps it (null: any). True when it was let go. */
    @Synchronized fun release(id: String, token: Long? = null): Boolean {
        val current = kept.value[id] ?: return false
        if (token != null && current != token) return false
        kept.update { it - id }
        return true
    }
}

/** Chooses the widget's run ([RunId]), or (without one) clears it to choose anew. */
class PickRunAction : ActionCallback, KoinComponent {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val widget = parameters[WidgetId] ?: return
        RunWidgetConfig.setRun(get(), widget, parameters[RunId])
        runCatching { RunWidget().update(context, glanceId) }
    }

    companion object {
        val WidgetId = ActionParameters.Key<Int>("widgetId")
        val RunId = ActionParameters.Key<String>("runId")
    }
}

/** Name in the manifest and the launcher's widget list: keep it. */
class RunWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = RunWidget()
}

/** Refreshes all run widgets: after local changes and after every sync. */
class RunWidgetUpdater(internal val context: Context) : SyncObserver {
    suspend fun removeOrphanedSettings(settings: LocalSettingsDao) {
        val ids = runCatching {
            AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, RunWidgetReceiver::class.java)).toSet()
        }.getOrNull() ?: return
        RunWidgetConfig.removeOrphans(settings, ids)
    }

    suspend fun updateAll() {
        runCatching { RunWidget().updateAll(context) }
    }

    override suspend fun onSynced(result: SyncResult) = updateAll()
}
