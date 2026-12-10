package dev.welles.notes.shopping.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import dev.welles.notes.core.android.WidgetInk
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
import dev.welles.notes.core.data.LocalSetting
import dev.welles.notes.core.android.PeriodicSyncWorker
import dev.welles.notes.core.data.LocalSettingsDao
import dev.welles.notes.core.sync.SyncController
import dev.welles.notes.core.sync.SyncObserver
import dev.welles.notes.core.sync.SyncResult
import dev.welles.notes.feature.shopping.ShoppingCategories
import dev.welles.notes.feature.shopping.ShoppingList
import dev.welles.notes.feature.shopping.SvgIcons
import dev.welles.notes.feature.shopping.data.CheckOffs
import dev.welles.notes.feature.shopping.data.ShoppingItem
import dev.welles.notes.feature.shopping.data.ShoppingRepository
import dev.welles.notes.feature.shopping.data.ShoppingStore
import dev.welles.notes.shopping.MainActivity
import dev.welles.notes.shopping.R
import dev.welles.notes.shopping.ShoppingApplication
import dev.welles.notes.shopping.SyncWorker
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.koin.core.component.KoinComponent
import org.koin.core.component.get
import kotlinx.coroutines.withContext
import org.koin.core.component.inject

/** The whole list travels to the launcher in one RemoteViews transaction: bounded, the rest as "+N". */
private const val MAX_ITEMS = 40

/** Product icons next to 15 sp text. */
private val ICON_SIZE = 20.dp

/** Height of an item line: dense, the whole line is still easy to hit. */
private val ROW_HEIGHT = 36.dp

/** Per-widget settings: device-local (core_local_setting), never synchronized. */
internal object ShoppingWidgetConfig {
    private const val PREFIX = "widget."
    fun inkKey(id: Int) = "${PREFIX}ink.$id"
    fun storeKey(id: Int) = "${PREFIX}store.$id"
    fun categoriesKey(id: Int) = "${PREFIX}categories.$id"

    /** [categories]: headings as in the app (on unless switched off). */
    data class Settings(val ink: WidgetInk, val store: String?, val categories: Boolean = true)

    private fun categories(stored: String?) = stored != OFF
    private const val OFF = "off"

    fun observe(settings: LocalSettingsDao, id: Int, night: Boolean): Flow<Settings> =
        combine(settings.observe(inkKey(id)), settings.observe(storeKey(id)), settings.observe(categoriesKey(id))) { ink, store, categories ->
            Settings(WidgetInk.of(ink, night), store, categories(categories))
        }.distinctUntilChanged()

    suspend fun get(settings: LocalSettingsDao, id: Int, night: Boolean) =
        Settings(WidgetInk.of(settings.get(inkKey(id)), night), settings.get(storeKey(id)), categories(settings.get(categoriesKey(id))))

    suspend fun save(settings: LocalSettingsDao, id: Int, value: Settings) {
        settings.put(LocalSetting(inkKey(id), value.ink.stored))
        if (value.store == null) settings.remove(storeKey(id)) else settings.put(LocalSetting(storeKey(id), value.store))
        if (value.categories) settings.remove(categoriesKey(id)) else settings.put(LocalSetting(categoriesKey(id), OFF))
    }

    suspend fun remove(settings: LocalSettingsDao, id: Int) {
        settings.remove(inkKey(id))
        settings.remove(storeKey(id))
        settings.remove(categoriesKey(id))
    }

    /** Settings of widgets that no longer exist (missed deletions, restored backups of another device). */
    suspend fun removeOrphans(settings: LocalSettingsDao, existing: Set<Int>) {
        settings.withPrefix(PREFIX)
            .filter { it.key.substringAfterLast('.').toIntOrNull()?.let { id -> id !in existing } ?: false }
            .forEach { settings.remove(it.key) }
    }
}

internal fun appIntent(context: Context, add: Boolean = false): Intent =
    Intent(context, MainActivity::class.java)
        .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .apply { if (add) putExtra(MainActivity.EXTRA_ADD, true) }

/**
 * The open items on the wallpaper, in the order of the app's list (with its category headings if wanted). Tapping one
 * checks it off; tapping it again while it is still shown struck through takes that back. "+" opens the input.
 */
class ShoppingWidget : GlanceAppWidget(), KoinComponent {
    private val repository: ShoppingRepository by inject()
    private val settings: LocalSettingsDao by inject()
    private val sync: SyncController by inject()
    private val checkOffs: CheckOffs by inject()

    // One layout for all sizes (the list is fluid).
    override val sizeMode = SizeMode.Single

    override suspend fun onDelete(context: Context, glanceId: GlanceId) =
        ShoppingWidgetConfig.remove(settings, GlanceAppWidgetManager(context).getAppWidgetId(glanceId))

    /**
     * [groups]: the items by category as in the app (one group without heading when headings are off); [lingering]:
     * checked here a moment ago, still shown struck through; [icons]: product icons as bitmaps, by item id; [drawing]: items
     * whose product icon the server is still drawing (it has AI, there is none yet).
     */
    internal data class State(
        val ink: WidgetInk,
        val store: ShoppingStore?,
        val groups: List<Pair<String?, List<ShoppingItem>>>,
        val lingering: Set<String> = emptySet(),
        val icons: Map<String, Bitmap> = emptyMap(),
        val drawing: Set<String> = emptySet(),
    ) {
        val items: List<ShoppingItem> get() = groups.flatMap { it.second }
    }

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val appWidgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
        // Collected inside the Glance session, so the widget follows changes while the session is alive.
        val iconPx = (ICON_SIZE.value * context.resources.displayMetrics.density).roundToInt()
        // Whether the server draws icons with AI (capability `ai`). Not known yet: not assumed, unlike the app, since a
        // widget is often drawn by a process that has not synced yet (and the first sync updates it before it knows).
        val productsAndAi = combine(repository.products, sync.state.map { "ai" in it.capabilities }.distinctUntilChanged()) { products, ai -> products to ai }
        val states = combine(
            repository.items, repository.stores, productsAndAi, ShoppingWidgetConfig.observe(settings, appWidgetId, WidgetInk.night(context)),
            checkOffs.lingering,
        ) { items, stores, (products, ai), config, lingering ->
            val store = ShoppingList.selected(config.store, stores)
            val grouped = ShoppingList.groups(ShoppingList.visible(items, stores, store), lingering)
            val groups = if (config.categories) grouped else listOf(null to grouped.flatMap { it.second })
            val shown = groups.flatMap { it.second }.take(MAX_ITEMS)
            val svgs = ShoppingList.icons(shown, products)
            State(
                ink = config.ink,
                store = stores.firstOrNull { it.id == store },
                groups = groups,
                lingering = lingering,
                icons = withContext(Dispatchers.Default) {
                    // Shared memory: the launcher gets a handle instead of the pixels, so 40 icons do not overflow the
                    // binder transaction that carries the whole list (about 1 MB).
                    svgs.mapNotNull { (id, svg) -> SvgIcons.render(svg, iconPx)?.asShared()?.let { id to it } }.toMap()
                },
                drawing = if (ai) shown.mapTo(HashSet()) { it.id } - svgs.keys else emptySet(),
            )
        }
        val initial = states.first()
        provideContent {
            val state = states.collectAsState(initial).value
            GlanceTheme { Content(context, state) }
        }
    }

    @Composable
    private fun Content(context: Context, state: State) {
        val ink = ColorProvider(state.ink.color)
        val inkVariant = ColorProvider(state.ink.variant)
        val openApp = actionStartActivity(appIntent(context))
        Column(GlanceModifier.fillMaxSize().padding(8.dp)) {
            Row(GlanceModifier.fillMaxWidth().padding(start = 6.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    state.store?.name ?: "Einkauf",
                    style = TextStyle(fontWeight = FontWeight.Medium, fontSize = 15.sp, color = ink),
                    maxLines = 1,
                    modifier = GlanceModifier.defaultWeight().clickable(openApp),
                )
                Box(
                    GlanceModifier.size(40.dp).cornerRadius(20.dp).background(GlanceTheme.colors.primary)
                        .clickable(actionStartActivity(appIntent(context, add = true))),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(ImageProvider(R.drawable.ic_widget_add), "Hinzufügen", GlanceModifier.size(24.dp), colorFilter = ColorFilter.tint(GlanceTheme.colors.onPrimary))
                }
            }
            if (state.items.isEmpty()) {
                Box(GlanceModifier.fillMaxSize().clickable(openApp), contentAlignment = Alignment.Center) {
                    Image(ImageProvider(R.drawable.ic_widget_cart), "Nichts zu kaufen", GlanceModifier.size(32.dp), colorFilter = ColorFilter.tint(inkVariant))
                }
            } else {
                // Bounded by items; a heading counts only with an item below it.
                val rows = buildList {
                    var count = 0
                    for ((category, list) in state.groups) {
                        if (count >= MAX_ITEMS) break
                        if (category != null) add(WidgetRow.Heading(category))
                        for (item in list) {
                            if (count >= MAX_ITEMS) break
                            add(WidgetRow.Item(item))
                            count++
                        }
                    }
                }
                val more = state.items.size - rows.count { it is WidgetRow.Item }
                LazyColumn {
                    items(rows, itemId = { it.key }) { row ->
                        when (row) {
                            is WidgetRow.Heading -> Text(
                                ShoppingCategories.label(row.category),
                                style = TextStyle(fontWeight = FontWeight.Medium, fontSize = 12.sp, color = inkVariant),
                                maxLines = 1,
                                modifier = GlanceModifier.fillMaxWidth().padding(start = 6.dp, top = 8.dp, bottom = 2.dp),
                            )
                            is WidgetRow.Item -> ItemRow(row.item, row.item.id in state.lingering, state.icons[row.item.id], row.item.id in state.drawing, ink, inkVariant)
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

/** One line of the widget's list. Ids from the item or category (stable across updates). */
internal sealed class WidgetRow {
    abstract val key: Long

    data class Heading(val category: String) : WidgetRow() {
        override val key get() = "h-$category".hashCode().toLong()
    }

    data class Item(val item: ShoppingItem) : WidgetRow() {
        override val key get() = item.id.hashCode().toLong()
    }
}

@Composable
private fun ItemRow(item: ShoppingItem, lingering: Boolean, icon: Bitmap?, drawing: Boolean, ink: ColorProvider, inkVariant: ColorProvider) {
    val text = TextStyle(fontSize = 15.sp, color = if (lingering) inkVariant else ink, textDecoration = if (lingering) TextDecoration.LineThrough else null)
    Row(
        GlanceModifier.fillMaxWidth().height(ROW_HEIGHT).padding(horizontal = 6.dp)
            .clickable(actionRunCallback<CheckItemAction>(actionParametersOf(CheckItemAction.ItemId to item.id))),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(
            ImageProvider(if (lingering) R.drawable.ic_widget_checked else R.drawable.ic_widget_unchecked),
            if (lingering) "Zurücknehmen" else "Abhaken",
            GlanceModifier.size(20.dp),
            colorFilter = ColorFilter.tint(inkVariant),
        )
        Spacer(GlanceModifier.width(10.dp))
        // The icon's place stays free without one, so names line up; while it is being drawn, a quiet placeholder (a
        // widget cannot breathe).
        when {
            icon != null -> Image(ImageProvider(icon), null, GlanceModifier.size(ICON_SIZE))
            drawing -> Image(ImageProvider(R.drawable.ic_widget_icon_pending), null, GlanceModifier.size(ICON_SIZE), colorFilter = ColorFilter.tint(inkVariant))
            else -> Spacer(GlanceModifier.size(ICON_SIZE))
        }
        Spacer(GlanceModifier.width(6.dp))
        Text(item.name, style = text, maxLines = 1, modifier = GlanceModifier.defaultWeight())
        item.quantity?.let {
            Spacer(GlanceModifier.width(6.dp))
            Text(it, style = TextStyle(fontSize = 13.sp, color = inkVariant, textDecoration = text.textDecoration), maxLines = 1)
        }
    }
}

/**
 * A tap on an item in the widget: checks it off (or takes that back while it is still shown), without opening the app,
 * and sends it to the server right away.
 */
class CheckItemAction : ActionCallback, KoinComponent {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val id = parameters[ItemId] ?: return
        get<CheckOffs>().toggle(id)
        // Right away: the change watcher may not see the first change of a cold start, and offline no sync follows.
        runCatching { ShoppingWidget().update(context, glanceId) }
        // Not awaited (the next tap would wait for it): WorkManager sends it as soon as there is network, even if the
        // process is gone by then. Without WorkManager at least the in-process sync.
        runCatching { PeriodicSyncWorker.syncSoon(context, SyncWorker::class.java, ShoppingApplication.SYNC_WORK_NAME) }
            .onFailure { get<SyncController>().requestSync() }
    }

    companion object {
        val ItemId = ActionParameters.Key<String>("itemId")
    }
}

/** Name in the manifest and the launcher's widget list: keep it. */
class ShoppingWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ShoppingWidget()
}

/** Refreshes all shopping widgets: after local changes (see [watchShoppingWidgets]) and every sync. */
class ShoppingWidgetUpdater(internal val context: Context) : SyncObserver {
    suspend fun removeOrphanedSettings(settings: LocalSettingsDao) {
        val ids = runCatching {
            AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, ShoppingWidgetReceiver::class.java)).toSet()
        }.getOrNull() ?: return
        ShoppingWidgetConfig.removeOrphans(settings, ids)
    }

    suspend fun updateAll() {
        runCatching { ShoppingWidget().updateAll(context) }
    }

    /** Called inside the sync (also from the background worker), so widgets are fresh before the process may die. */
    override suspend fun onSynced(result: SyncResult) = updateAll()
}

/** Marker of the list's content: changes whenever an item, its state, a shop or a product icon changes. */
internal fun ShoppingRepository.changes(): Flow<Int> =
    combine(items, stores, products) { i, s, p -> listOf(i, s, p.map { it.id to it.icon }).hashCode() }.distinctUntilChanged()
