package dev.welles.notes.tasks.widget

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
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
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
import dev.welles.notes.core.android.PeriodicSyncWorker
import dev.welles.notes.core.data.ContextRepository
import dev.welles.notes.core.data.LocalSetting
import dev.welles.notes.core.data.LocalSettingsDao
import dev.welles.notes.core.data.NotesContext
import dev.welles.notes.core.data.resolve
import dev.welles.notes.core.sync.SyncController
import dev.welles.notes.core.sync.SyncObserver
import dev.welles.notes.core.sync.SyncResult
import dev.welles.notes.core.ui.AppIntents
import dev.welles.notes.core.android.WidgetInk
import dev.welles.notes.core.ui.NoteColors
import dev.welles.notes.feature.tasks.SvgIcons
import dev.welles.notes.feature.tasks.TaskDates
import dev.welles.notes.feature.tasks.TaskGroup
import dev.welles.notes.feature.tasks.TaskList
import dev.welles.notes.feature.tasks.TaskSort
import dev.welles.notes.feature.tasks.TaskView
import dev.welles.notes.feature.tasks.data.Task
import dev.welles.notes.feature.tasks.data.TaskCheckOffs
import dev.welles.notes.feature.tasks.data.TaskRepository
import dev.welles.notes.feature.tasks.ui.PriorityColors
import dev.welles.notes.tasks.MainActivity
import dev.welles.notes.tasks.R
import dev.welles.notes.tasks.SyncWorker
import dev.welles.notes.tasks.TasksApplication
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.koin.core.component.KoinComponent
import org.koin.core.component.get
import org.koin.core.component.inject

/** The whole list travels to the launcher in one RemoteViews transaction: bounded, the rest as "+N". */
private const val MAX_TASKS = 40

/** Task icons next to 15 sp text. */
private val ICON_SIZE = 20.dp

/** Height of a task line: dense, the whole line is still easy to hit. */
private val ROW_HEIGHT = 36.dp

/** Per-widget settings: device-local (core_local_setting), never synchronized. */
internal object TasksWidgetConfig {
    private const val PREFIX = "widget."
    fun contextKey(id: Int) = "${PREFIX}context.$id"
    fun groupKey(id: Int) = "${PREFIX}group.$id"
    fun sortKey(id: Int) = "${PREFIX}sort.$id"
    fun inkKey(id: Int) = "${PREFIX}ink.$id"
    fun todayKey(id: Int) = "${PREFIX}today.$id"
    private const val ON = "on"

    /** [contextId] null: not configured yet (the default context is shown). */
    data class Settings(val contextId: String?, val view: TaskView, val ink: WidgetInk)

    fun observe(settings: LocalSettingsDao, id: Int, night: Boolean): Flow<Settings> =
        combine(
            settings.observe(contextKey(id)), settings.observe(groupKey(id)), settings.observe(sortKey(id)), settings.observe(inkKey(id)), settings.observe(todayKey(id)),
        ) { context, group, sort, ink, today ->
            Settings(context, TaskView(group == ON, TaskSort.of(sort), today == ON), WidgetInk.of(ink, night))
        }.distinctUntilChanged()

    suspend fun get(settings: LocalSettingsDao, id: Int, night: Boolean) = Settings(
        settings.get(contextKey(id)),
        TaskView(settings.get(groupKey(id)) == ON, TaskSort.of(settings.get(sortKey(id))), settings.get(todayKey(id)) == ON),
        WidgetInk.of(settings.get(inkKey(id)), night),
    )

    suspend fun save(settings: LocalSettingsDao, id: Int, value: Settings) {
        if (value.contextId == null) settings.remove(contextKey(id)) else settings.put(LocalSetting(contextKey(id), value.contextId))
        if (value.view.groupByPriority) settings.put(LocalSetting(groupKey(id), ON)) else settings.remove(groupKey(id))
        settings.put(LocalSetting(sortKey(id), value.view.sort.stored))
        settings.put(LocalSetting(inkKey(id), value.ink.stored))
        if (value.view.todayOnly) settings.put(LocalSetting(todayKey(id), ON)) else settings.remove(todayKey(id))
    }

    suspend fun remove(settings: LocalSettingsDao, id: Int) {
        settings.remove(contextKey(id))
        settings.remove(groupKey(id))
        settings.remove(sortKey(id))
        settings.remove(inkKey(id))
        settings.remove(todayKey(id))
    }

    /** Settings of widgets that no longer exist (missed deletions, restored backups of another device). */
    suspend fun removeOrphans(settings: LocalSettingsDao, existing: Set<Int>) {
        settings.withPrefix(PREFIX)
            .filter { it.key.substringAfterLast('.').toIntOrNull()?.let { id -> id !in existing } ?: false }
            .forEach { settings.remove(it.key) }
    }
}

/**
 * Opens the app in [contextId]; with [add] the editor for a new task there, with [task] that task's editor, with [today]
 * its list with "Heute" on (as the widget shows it; a new task then starts on today).
 */
internal fun appIntent(context: Context, contextId: String?, add: Boolean = false, task: String? = null, today: Boolean = false): Intent =
    Intent(context, MainActivity::class.java)
        .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        // Distinct per context and purpose: otherwise the launcher reuses one PendingIntent for all widgets (and tasks).
        .setData(
            android.net.Uri.parse(
                "tasks://widget/${contextId ?: "default"}" + when {
                    task != null -> "/task/${android.net.Uri.encode(task)}"
                    add -> "/add" + if (today) "/today" else ""
                    today -> "/today"
                    else -> ""
                },
            ),
        )
        .apply {
            contextId?.let { putExtra(AppIntents.EXTRA_CONTEXT, it) }
            if (add) putExtra(MainActivity.EXTRA_ADD, true)
            task?.let { putExtra(MainActivity.EXTRA_OPEN_TASK, it) }
            if (today) putExtra(MainActivity.EXTRA_TODAY, true)
        }

/**
 * The open tasks of one context on the home screen, sorted and grouped as chosen for this widget. Tapping a box ticks
 * the task; tapping it again while it is still shown struck through takes that back. Tapping a task opens it in the
 * app, the rest opens the app there.
 */
class TasksWidget : GlanceAppWidget(), KoinComponent {
    private val repository: TaskRepository by inject()
    private val contexts: ContextRepository by inject()
    private val settings: LocalSettingsDao by inject()
    private val checkOffs: TaskCheckOffs by inject()

    // One layout for all sizes (the list is fluid).
    override val sizeMode = SizeMode.Single

    override suspend fun onDelete(context: Context, glanceId: GlanceId) =
        TasksWidgetConfig.remove(settings, GlanceAppWidgetManager(context).getAppWidgetId(glanceId))

    /** [lingering]: ticked a moment ago, still shown struck through; [icons]: task icons as bitmaps, by task id. */
    internal data class State(
        val context: NotesContext?,
        val ink: WidgetInk,
        val groups: List<TaskGroup>,
        val todayOnly: Boolean = false,
        val lingering: Set<String> = emptySet(),
        val icons: Map<String, Bitmap> = emptyMap(),
    ) {
        val tasks: List<Task> get() = groups.flatMap { it.tasks }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val appWidgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
        val iconPx = (ICON_SIZE.value * context.resources.displayMetrics.density).roundToInt()
        // Placed before the app was ever opened: the default context must exist to be shown.
        runCatching { contexts.ensureDefaultContext() }
        NewDayReceiver.schedule(context)
        // Collected inside the Glance session, so the widget follows changes while the session is alive.
        val states = combine(TasksWidgetConfig.observe(settings, appWidgetId, WidgetInk.night(context)), contexts.contexts, checkOffs.lingering) { config, list, lingering ->
            Triple(config, list.resolve(config.contextId), lingering)
        }.distinctUntilChanged().flatMapLatest { (config, ctx, lingering) ->
            val tasks = if (ctx == null) kotlinx.coroutines.flow.flowOf(emptyList()) else repository.visible(ctx.id, lingering)
            // Again when a new day starts: "Heute" shows the new day's tasks.
            combine(tasks, TaskDates().todays) { list, today ->
                val groups = TaskList.arrange(list, config.view, today, lingering)
                val shown = groups.flatMap { it.tasks }.take(MAX_TASKS)
                State(
                    context = ctx,
                    ink = config.ink,
                    todayOnly = config.view.todayOnly,
                    groups = groups,
                    lingering = lingering,
                    icons = withContext(Dispatchers.Default) {
                        // Shared memory: the launcher gets a handle instead of the pixels, so 40 icons do not overflow
                        // the binder transaction that carries the whole list (about 1 MB).
                        shown.mapNotNull { t -> t.icon?.let { SvgIcons.render(it, iconPx) }?.asShared()?.let { t.id to it } }.toMap()
                    },
                )
            }
        }
        val initial = states.first()
        provideContent {
            val state = states.collectAsState(initial).value
            GlanceTheme { Content(context, state) }
        }
    }

    @Composable
    private fun Content(context: Context, state: State) {
        // No frame: header and tasks sit on the wallpaper, as in the other widgets.
        val ink = ColorProvider(state.ink.color)
        val inkVariant = ColorProvider(state.ink.variant)
        val contextId = state.context?.id
        // A widget showing "Heute" opens the app's list with "Heute" on, so both show the same tasks.
        val openApp = actionStartActivity(appIntent(context, contextId, today = state.todayOnly))
        Column(GlanceModifier.fillMaxSize().padding(8.dp)) {
            Row(GlanceModifier.fillMaxWidth().padding(start = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(GlanceModifier.defaultWeight().clickable(openApp), verticalAlignment = Alignment.CenterVertically) {
                    Box(GlanceModifier.size(10.dp).cornerRadius(5.dp).background(ColorProvider(NoteColors.accent(state.context?.color)))) {}
                    Spacer(GlanceModifier.width(8.dp))
                    Text(
                        (state.context?.name ?: "Aufgaben") + if (state.todayOnly) " · Heute" else "",
                        style = TextStyle(fontWeight = FontWeight.Medium, fontSize = 15.sp, color = ink),
                        maxLines = 1,
                    )
                }
                Box(
                    GlanceModifier.size(40.dp).cornerRadius(20.dp).background(GlanceTheme.colors.primary)
                        .clickable(actionStartActivity(appIntent(context, contextId, add = true, today = state.todayOnly))),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(ImageProvider(R.drawable.ic_widget_add), "Neue Aufgabe", GlanceModifier.size(24.dp), colorFilter = ColorFilter.tint(GlanceTheme.colors.onPrimary))
                }
            }
            if (state.tasks.isEmpty()) {
                Box(GlanceModifier.fillMaxSize().clickable(openApp), contentAlignment = Alignment.Center) {
                    Image(ImageProvider(R.drawable.ic_widget_done), "Keine Aufgaben", GlanceModifier.size(32.dp), colorFilter = ColorFilter.tint(inkVariant))
                }
            } else {
                // Bounded by tasks; a gap between priority groups (their colours tell them apart).
                val rows = buildList {
                    var count = 0
                    for ((i, group) in state.groups.withIndex()) {
                        if (count >= MAX_TASKS) break
                        if (i > 0) add(WidgetRow.Gap(group.priority))
                        for (task in group.tasks) {
                            if (count >= MAX_TASKS) break
                            add(WidgetRow.Item(task))
                            count++
                        }
                    }
                }
                val more = state.tasks.size - rows.count { it is WidgetRow.Item }
                LazyColumn {
                    items(rows, itemId = { it.key }) { row ->
                        when (row) {
                            is WidgetRow.Gap -> Spacer(GlanceModifier.height(8.dp))
                            is WidgetRow.Item -> TaskRow(
                                row.task, row.task.id in state.lingering, state.icons[row.task.id],
                                actionStartActivity(appIntent(context, contextId, task = row.task.id)), ink, inkVariant,
                            )
                        }
                    }
                    if (more > 0) item {
                        Box(GlanceModifier.fillMaxWidth().padding(vertical = 8.dp).clickable(openApp), contentAlignment = Alignment.Center) {
                            Text("+$more", style = TextStyle(fontWeight = FontWeight.Medium, color = inkVariant))
                        }
                    }
                }
            }
        }
    }
}

/** One line of the widget's list. Ids from the task or group (stable across updates). */
internal sealed class WidgetRow {
    abstract val key: Long

    /** Space before the group of [priority]. */
    data class Gap(val priority: Int?) : WidgetRow() {
        override val key get() = "gap-$priority".hashCode().toLong()
    }

    data class Item(val task: Task) : WidgetRow() {
        override val key get() = task.id.hashCode().toLong()
    }
}

@Composable
private fun TaskRow(
    task: Task,
    lingering: Boolean,
    icon: Bitmap?,
    openTask: androidx.glance.action.Action,
    ink: androidx.glance.unit.ColorProvider,
    inkVariant: androidx.glance.unit.ColorProvider,
) {
    val text = TextStyle(fontSize = 15.sp, color = if (lingering) inkVariant else ink, textDecoration = if (lingering) TextDecoration.LineThrough else null)
    Row(GlanceModifier.fillMaxWidth().height(ROW_HEIGHT), verticalAlignment = Alignment.CenterVertically) {
        Box(
            GlanceModifier.size(48.dp, ROW_HEIGHT).clickable(actionRunCallback<CompleteTaskAction>(actionParametersOf(CompleteTaskAction.TaskId to task.id))),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                ImageProvider(if (lingering) R.drawable.ic_widget_box_checked else R.drawable.ic_widget_box),
                (if (lingering) "Zurücknehmen" else "Erledigt") + (task.priority?.let { ", Priorität $it" } ?: ""),
                GlanceModifier.size(22.dp),
                colorFilter = ColorFilter.tint(ColorProvider(PriorityColors.of(task.priority))),
            )
        }
        Row(GlanceModifier.defaultWeight().height(ROW_HEIGHT).clickable(openTask), verticalAlignment = Alignment.CenterVertically) {
            // The icon's place stays free without one, so titles line up.
            if (icon != null) Image(ImageProvider(icon), null, GlanceModifier.size(ICON_SIZE)) else Spacer(GlanceModifier.size(ICON_SIZE))
            Spacer(GlanceModifier.width(8.dp))
            Text(task.title, style = text, maxLines = 1, modifier = GlanceModifier.defaultWeight())
        }
    }
}

/**
 * A tap on a task's box in the widget: ticks it (or takes that back while it is still shown), without opening the
 * app, and sends it to the server soon.
 */
class CompleteTaskAction : ActionCallback, KoinComponent {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val id = parameters[TaskId] ?: return
        get<TaskCheckOffs>().toggle(id)
        // Right away: the change watcher may not see the first change of a cold start.
        runCatching { TasksWidget().update(context, glanceId) }
        // Not awaited (the next tap would wait for it): WorkManager sends it as soon as there is network, even if the
        // process is gone by then. Without WorkManager at least the in-process sync.
        runCatching { PeriodicSyncWorker.syncSoon(context, SyncWorker::class.java, TasksApplication.SYNC_WORK_NAME) }
            .onFailure { get<SyncController>().requestSync() }
    }

    companion object {
        val TaskId = ActionParameters.Key<String>("taskId")
    }
}

/** Name in the manifest and the launcher's widget list: keep it. */
class TasksWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = TasksWidget()
}

/** Refreshes all tasks widgets: after local changes (see [watch]) and every sync. */
class TasksWidgetUpdater(internal val context: Context) : SyncObserver {
    suspend fun removeOrphanedSettings(settings: LocalSettingsDao) {
        val ids = runCatching {
            AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, TasksWidgetReceiver::class.java)).toSet()
        }.getOrNull() ?: return
        TasksWidgetConfig.removeOrphans(settings, ids)
    }

    suspend fun updateAll() {
        runCatching { TasksWidget().updateAll(context) }
    }

    /** Called inside the sync (also from the background worker), so widgets are fresh before the process may die. */
    override suspend fun onSynced(result: SyncResult) = updateAll()
}
