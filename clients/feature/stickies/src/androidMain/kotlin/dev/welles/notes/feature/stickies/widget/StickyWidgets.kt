package dev.welles.notes.feature.stickies.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.ColorFilter
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.ContentScale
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
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import androidx.glance.color.ColorProvider as DayNightColorProvider
import dev.welles.notes.core.data.ContextRepository
import dev.welles.notes.core.data.NotesContext
import dev.welles.notes.core.data.resolve
import dev.welles.notes.feature.stickies.R
import dev.welles.notes.core.data.LocalSetting
import dev.welles.notes.core.data.LocalSettingsDao
import dev.welles.notes.core.sync.SyncObserver
import dev.welles.notes.core.ui.AppIntents
import dev.welles.notes.core.ui.NoteColors
import dev.welles.notes.feature.stickies.data.Sticky
import dev.welles.notes.feature.stickies.data.preview
import dev.welles.notes.feature.stickies.data.StickyRepository
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

private val NoteText = ColorProvider(NoteColors.text)

/** List widgets show at most this many stickies (the rest as "+N", which opens the app). */
private const val MAX_LIST_ITEMS = 30

/**
 * Widgets have no background of their own: only their elements (stickies on paper) and text directly on the
 * wallpaper, whose colour is the only choice (Glance has no text shadow). Old "opaque" settings read as light.
 */
internal enum class WidgetBackground(val stored: String) {
    TransparentLight("light"), TransparentDark("dark");

    companion object {
        fun of(stored: String?) = ofOrNull(stored) ?: TransparentLight

        fun ofOrNull(stored: String?) = entries.firstOrNull { it.stored == stored }
    }
}

/** Text colours on the wallpaper. */
private fun WidgetBackground.onWallpaper() =
    if (this == WidgetBackground.TransparentDark) NoteText else ColorProvider(Color.White)

private val VariantOnDark = Color(0xDDFFFFFF)
private val VariantOnLight = Color(0xCC202124)

private fun WidgetBackground.onWallpaperVariant() =
    ColorProvider(if (this == WidgetBackground.TransparentDark) VariantOnLight else VariantOnDark)

/**
 * Ink of the single sticky widget's empty state. Without a choice (that widget had none before) it follows the
 * system: light text in dark mode, dark text otherwise, resolved by the launcher so it also follows a later switch.
 */
private fun WidgetBackground?.onWallpaperVariantOrSystem(): ColorProvider =
    this?.onWallpaperVariant() ?: DayNightColorProvider(day = VariantOnLight, night = VariantOnDark)

/** Per-widget settings – device-local (core_local_setting), never synchronized. */
internal object WidgetConfig {
    private const val PREFIX = "widget."

    /** Which sticky a single widget shows. */
    fun key(appWidgetId: Int) = "${PREFIX}sticky.$appWidgetId"

    /** Which context a context widget shows. */
    fun contextKey(appWidgetId: Int) = "${PREFIX}context.$appWidgetId"

    /** [WidgetBackground.stored]; absent = light text. */
    fun backgroundKey(appWidgetId: Int) = "${PREFIX}background.$appWidgetId"

    fun observeBackground(settings: LocalSettingsDao, appWidgetId: Int): Flow<WidgetBackground> =
        settings.observe(backgroundKey(appWidgetId)).map(WidgetBackground::of).distinctUntilChanged()

    /** The ink chosen for the widget, null if none was. */
    fun observeChosenBackground(settings: LocalSettingsDao, appWidgetId: Int): Flow<WidgetBackground?> =
        settings.observe(backgroundKey(appWidgetId)).map(WidgetBackground::ofOrNull).distinctUntilChanged()

    suspend fun background(settings: LocalSettingsDao, appWidgetId: Int) = WidgetBackground.of(settings.get(backgroundKey(appWidgetId)))

    suspend fun chosenBackground(settings: LocalSettingsDao, appWidgetId: Int) = WidgetBackground.ofOrNull(settings.get(backgroundKey(appWidgetId)))

    suspend fun setBackground(settings: LocalSettingsDao, appWidgetId: Int, background: WidgetBackground) {
        settings.put(LocalSetting(backgroundKey(appWidgetId), background.stored))
    }

    /** Widgets removed from the home screen leave no settings behind. */
    suspend fun remove(settings: LocalSettingsDao, appWidgetId: Int) {
        settings.remove(key(appWidgetId))
        settings.remove(contextKey(appWidgetId))
        settings.remove(backgroundKey(appWidgetId))
    }

    /**
     * Removes settings of widgets that no longer exist: missed deletions, and settings restored from a backup of another
     * device, whose widget ids would otherwise apply to unrelated new widgets.
     */
    suspend fun removeOrphans(settings: LocalSettingsDao, existingIds: Set<Int>) {
        settings.withPrefix(PREFIX)
            .filter { it.key.substringAfterLast('.').toIntOrNull()?.let { id -> id !in existingIds } ?: false }
            .forEach { settings.remove(it.key) }
    }
}

internal fun appIntent(context: Context, configure: Intent.() -> Unit): Intent =
    (context.packageManager.getLaunchIntentForPackage(context.packageName) ?: Intent())
        .apply { flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP }
        .apply(configure)

/** "Stickies" principle: one sticky on the home screen in its colour. Tap opens it in the app. Scalable. */
class SingleStickyWidget : GlanceAppWidget(), KoinComponent {
    private val repository: StickyRepository by inject()
    private val contexts: ContextRepository by inject()
    private val settings: LocalSettingsDao by inject()

    override val sizeMode = SizeMode.Single

    override suspend fun onDelete(context: Context, glanceId: GlanceId) =
        WidgetConfig.remove(settings, GlanceAppWidgetManager(context).getAppWidgetId(glanceId))

    sealed interface State {
        data class Show(val sticky: Sticky, val image: Bitmap? = null) : State
        data object Deleted : State
        data class OtherContext(val sticky: Sticky) : State
        data object NotConfigured : State
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val appWidgetId = GlanceAppWidgetManager(context).getAppWidgetId(id)
        // Collected inside the Glance session, so the widget follows changes while the session is alive.
        val states = combine(settings.observe(WidgetConfig.key(appWidgetId)), contexts.activeContextId) { sid, active -> sid to (active ?: contexts.defaultId) }
            .flatMapLatest { (stickyId, active) ->
                if (stickyId == null) flowOf(State.NotConfigured)
                else repository.observe(stickyId, Unit).flatMapLatest { sticky ->
                    when {
                        sticky == null || sticky.deleted -> flowOf(State.Deleted)
                        sticky.contextId != active -> flowOf(State.OtherContext(sticky))
                        else -> WidgetImages.first(sticky.text, WidgetImages.SINGLE_EDGE_PX).map { State.Show(sticky, it) }
                    }
                }
            }
        val backgrounds = WidgetConfig.observeChosenBackground(settings, appWidgetId)
        val initial = states.first()
        val initialBackground = withTimeoutOrNull(5.seconds) { backgrounds.first() }
        provideContent {
            val state by states.collectAsState(initial)
            val background by backgrounds.collectAsState(initialBackground)
            GlanceTheme { Content(context, appWidgetId, state, background) }
        }
    }

    @Composable
    /** The widget is the sticky itself: its paper, no frame around it. */
    private fun Content(context: Context, appWidgetId: Int, state: State, background: WidgetBackground?) {
        when (state) {
            is State.Show -> {
                val s = state.sticky
                val open = actionStartActivity(appIntent(context) { putExtra(AppIntents.EXTRA_OPEN_STICKY, s.id) })
                Column(GlanceModifier.fillMaxSize().cornerRadius(16.dp).background(NoteColors.background(s.color)).padding(12.dp).clickable(open)) {
                    StickyText(s, NoteText, state.image)
                }
            }
            // Without a sticky of its own, a tap chooses one (also for a widget the launcher kept after a cancelled placement).
            State.Deleted -> Empty(context, "Gelöscht", background, chooseIntent(context, appWidgetId))
            is State.OtherContext -> Empty(context, "Anderer Kontext", background, appIntent(context) {})
            State.NotConfigured -> Empty(context, "Kein Sticky", background, chooseIntent(context, appWidgetId))
        }
    }

    /** The configuration screen of this widget, to choose its sticky. */
    private fun chooseIntent(context: Context, appWidgetId: Int) =
        Intent(context, SingleStickyWidgetConfigActivity::class.java)
            // A task of its own (see its taskAffinity in the manifest): the app's task stays as it is. Cleared, so
            // a chooser left with Home comes back with a fresh list.
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            // Distinct per widget: otherwise the launcher reuses one PendingIntent for all of them.
            .setData(android.net.Uri.parse("stickies://widget/single/$appWidgetId/choose"))
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)

    @Composable
    private fun StickyText(s: Sticky, color: ColorProvider, image: Bitmap?) {
        val (heading, body) = s.preview(dropImages = image != null)
        heading?.let { Text(it, style = TextStyle(fontWeight = FontWeight.Bold, fontSize = 15.sp, color = color), maxLines = 2) }
        // The first image under the heading (a widget has room for one).
        if (image != null) Image(
            ImageProvider(image), null, GlanceModifier.fillMaxWidth().padding(vertical = 4.dp).cornerRadius(6.dp), contentScale = ContentScale.Fit,
        )
        if (body.isNotEmpty()) Text(body, style = TextStyle(fontSize = 14.sp, color = color))
    }

    @Composable
    /** No sticky to show: no paper either, only icon and text on the wallpaper in the widget's ink. */
    private fun Empty(context: Context, title: String, background: WidgetBackground?, onTap: Intent) {
        val color = background.onWallpaperVariantOrSystem()
        Column(
            GlanceModifier.fillMaxSize().padding(12.dp).clickable(actionStartActivity(onTap)),
            verticalAlignment = Alignment.CenterVertically,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Image(ImageProvider(R.drawable.ic_widget_note), null, GlanceModifier.size(28.dp), colorFilter = ColorFilter.tint(color))
            Spacer(GlanceModifier.height(6.dp))
            Text(title, style = TextStyle(fontWeight = FontWeight.Medium, color = color), maxLines = 2)
        }
    }
}

/** Overview: pinned stickies of the active context (scrollable) and a "+" for quick capture. */
class PinnedStickiesWidget : GlanceAppWidget(), KoinComponent {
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
        val data = combine(contexts.contexts, contexts.activeContextId) { list, active ->
            list.resolve(active)
        }.flatMapLatest { ctx ->
            if (ctx == null) flowOf(null to emptyList()) else repository.observePinned(ctx.id).map { ctx to it }
        }.withThumbnails()
        val backgrounds = WidgetConfig.observeBackground(settings, appWidgetId)
        val initial = data.first()
        val initialBackground = backgrounds.first()
        provideContent {
            val (ctx, pinned, thumbnails) = data.collectAsState(initial).value
            val background by backgrounds.collectAsState(initialBackground)
            GlanceTheme { StickyListContent(context, ctx, pinned, background, R.drawable.ic_widget_pin, "Nichts angepinnt", thumbnails = thumbnails) }
        }
    }
}

/**
 * List widget body shared by "Angepinnt" and "Kontext": header like the app's top bar (context dot + name, "+")
 * and the stickies on their paper. [inContext] goes on the header and "+" intents (e.g. switch to that context first).
 */
@Composable
internal fun StickyListContent(
    context: Context,
    ctx: NotesContext?,
    stickies: List<Sticky>,
    background: WidgetBackground,
    emptyIcon: Int,
    emptyLabel: String,
    showPins: Boolean = false,
    thumbnails: Map<String, Bitmap> = emptyMap(),
    inContext: Intent.() -> Unit = {},
) {
    // No frame: header and "+" sit on the wallpaper, the stickies keep their paper.
    val onFrame = background.onWallpaper()
    val onFrameVariant = background.onWallpaperVariant()
    val openApp = actionStartActivity(appIntent(context, inContext))
    Column(GlanceModifier.fillMaxSize().padding(8.dp)) {
        Row(GlanceModifier.fillMaxWidth().padding(start = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(GlanceModifier.defaultWeight().clickable(openApp), verticalAlignment = Alignment.CenterVertically) {
                Box(GlanceModifier.size(10.dp).cornerRadius(5.dp).background(NoteColors.accent(ctx?.color))) {}
                Spacer(GlanceModifier.width(8.dp))
                Text(ctx?.name.orEmpty(), style = TextStyle(fontWeight = FontWeight.Medium, fontSize = 15.sp, color = onFrame), maxLines = 1)
            }
            Box(
                GlanceModifier.size(40.dp).cornerRadius(20.dp).background(GlanceTheme.colors.primary)
                    .clickable(actionStartActivity(appIntent(context) { inContext(); putExtra(AppIntents.EXTRA_CAPTURE, true) })),
                contentAlignment = Alignment.Center,
            ) {
                Image(ImageProvider(R.drawable.ic_widget_add), "Neu", GlanceModifier.size(24.dp), colorFilter = ColorFilter.tint(GlanceTheme.colors.onPrimary))
            }
        }
        if (stickies.isEmpty()) {
            Box(GlanceModifier.fillMaxSize().clickable(openApp), contentAlignment = Alignment.Center) {
                Image(ImageProvider(emptyIcon), emptyLabel, GlanceModifier.size(32.dp), colorFilter = ColorFilter.tint(onFrameVariant))
            }
        } else {
            // Bounded: the whole list travels to the launcher in one RemoteViews transaction; too large and
            // Android rejects it, leaving the widget on "loading" for good.
            val shown = stickies.take(MAX_LIST_ITEMS)
            val more = stickies.size - shown.size
            LazyColumn {
                items(shown, itemId = { it.id.hashCode().toLong() }) { s ->
                    Column(GlanceModifier.fillMaxWidth().padding(bottom = 6.dp)) {
                        Column(
                            GlanceModifier.fillMaxWidth().cornerRadius(12.dp).background(NoteColors.background(s.color)).padding(10.dp)
                                .clickable(actionStartActivity(appIntent(context) { inContext(); putExtra(AppIntents.EXTRA_OPEN_STICKY, s.id) })),
                        ) {
                            val thumbnail = thumbnails[s.id]
                            val (heading, body) = s.preview(dropImages = thumbnail != null).let { (h, b) -> h?.take(80) to b.take(240) }
                            Row(GlanceModifier.fillMaxWidth()) {
                                Column(GlanceModifier.defaultWeight()) {
                                    heading?.let { Text(it, style = TextStyle(fontWeight = FontWeight.Bold, color = NoteText), maxLines = 1) }
                                    if (body.isNotEmpty()) Text(body, style = TextStyle(fontSize = 13.sp, color = NoteText), maxLines = 4)
                                }
                                if (thumbnail != null) Image(
                                    ImageProvider(thumbnail), null, GlanceModifier.padding(start = 8.dp).size(48.dp).cornerRadius(6.dp), contentScale = ContentScale.Crop,
                                )
                                if (showPins && s.pinned) Image(ImageProvider(R.drawable.ic_widget_pin), "angepinnt",
                                    GlanceModifier.size(14.dp), colorFilter = ColorFilter.tint(ColorProvider(NoteColors.text.copy(alpha = .55f))))
                            }
                        }
                        Spacer(GlanceModifier.height(0.dp))
                    }
                }
                if (more > 0) item {
                    Box(GlanceModifier.fillMaxWidth().padding(vertical = 8.dp).clickable(openApp), contentAlignment = Alignment.Center) {
                        Text("+$more", style = TextStyle(fontWeight = FontWeight.Medium, color = onFrameVariant))
                    }
                }
            }
        }
    }
}

class SingleStickyWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = SingleStickyWidget()
}

class PinnedStickiesWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = PinnedStickiesWidget()
}

/** Refreshes all sticky widgets (after local changes, context switches and every sync). */
class StickyWidgetUpdater(private val context: Context) : SyncObserver {
    /** See [WidgetConfig.removeOrphans]; skipped if the widget ids cannot be determined. */
    suspend fun removeOrphanedSettings(settings: LocalSettingsDao) {
        val ids = runCatching {
            val manager = AppWidgetManager.getInstance(context)
            listOf(SingleStickyWidgetReceiver::class.java, PinnedStickiesWidgetReceiver::class.java, ContextStickiesWidgetReceiver::class.java)
                .flatMap { manager.getAppWidgetIds(ComponentName(context, it)).toList() }.toSet()
        }.getOrNull() ?: return
        WidgetConfig.removeOrphans(settings, ids)
    }

    suspend fun updateAll() {
        runCatching { SingleStickyWidget().updateAll(context) }
        runCatching { PinnedStickiesWidget().updateAll(context) }
        runCatching { ContextStickiesWidget().updateAll(context) }
    }

    /** Called inside the sync (also from the background worker), so widgets are fresh before the process may die. */
    override suspend fun onSynced(result: dev.welles.notes.core.sync.SyncResult) = updateAll()
}

internal suspend fun saveWidgetSticky(settings: LocalSettingsDao, appWidgetId: Int, stickyId: String) =
    settings.put(LocalSetting(WidgetConfig.key(appWidgetId), stickyId))

/** A list widget's data: its context, the stickies and the previews of their first images. */
internal data class StickyListData(val context: NotesContext?, val stickies: List<Sticky>, val thumbnails: Map<String, Bitmap> = emptyMap())

@OptIn(ExperimentalCoroutinesApi::class)
internal fun Flow<Pair<NotesContext?, List<Sticky>>>.withThumbnails(): Flow<StickyListData> =
    flatMapLatest { (ctx, list) -> WidgetImages.thumbnails(list).map { StickyListData(ctx, list, it) } }
