package dev.welles.notes.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import kotlin.math.ceil
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.MoveToInbox
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import dev.welles.notes.core.ui.ToolButton
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.VerticalAlignBottom
import androidx.compose.material.icons.filled.VerticalAlignTop
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.welles.notes.core.data.ContextRepository
import dev.welles.notes.core.data.LocalSetting
import dev.welles.notes.core.data.LocalSettingsDao
import dev.welles.notes.core.ui.ColorRow
import dev.welles.notes.core.ui.NoteColors
import dev.welles.notes.core.ui.MarkdownHighlight
import dev.welles.notes.core.model.Markdown
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import dev.welles.notes.core.ui.MarkdownContent
import dev.welles.notes.feature.stickies.ui.LocalStickyFont
import dev.welles.notes.core.ui.pasteImages
import dev.welles.notes.core.ui.rememberImageInsertion
import dev.welles.notes.feature.stickies.ui.StickyPaper
import dev.welles.notes.core.ui.NotesTheme
import dev.welles.notes.feature.stickies.StickyDesktopPlacement
import dev.welles.notes.feature.stickies.data.Sticky
import dev.welles.notes.feature.stickies.data.StickyRepository
import java.awt.MouseInfo
import java.awt.Point
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.swing.Swing
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** Device-local state of one desktop sticky window (core_local_setting, per context). */
@Serializable
data class StickyWindowState(
    val stickyId: String,
    val x: Int,
    val y: Int,
    val width: Int = DefaultWidth,
    /** Follows the content (see [StickyWindowContent]); kept so the window opens at its last height. */
    val height: Int = 80,
    val layer: X11Hints.Layer = X11Hints.Layer.Normal,
)

/**
 * Stickies as their own borderless windows directly on the desktop ("Stickies"). Only windows of the active context
 * are shown; on a context switch the old ones close and the new context's ones are restored. Window state is device-local.
 * Each window gets WM_CLASS / role `notes-sticky` and the title "Sticky: …" for KWin window rules.
 */
class DesktopStickyWindows(
    private val repository: StickyRepository,
    private val contexts: ContextRepository,
    private val settings: LocalSettingsDao,
    private val font: StickyFontSetting,
    private val scope: CoroutineScope,
) : StickyDesktopPlacement {
    private val json = Json { ignoreUnknownKeys = true }
    private val windows = mutableMapOf<String, ComposeWindow>()
    /** Each window's layer, also shown in its layer menu (changed there or by a rescue). */
    private val layers = mutableMapOf<String, MutableStateFlow<X11Hints.Layer>>()
    private val desktopIds = MutableStateFlow(emptySet<String>())
    override val onDesktop: StateFlow<Set<String>> = desktopIds.asStateFlow()
    private var states = mutableListOf<StickyWindowState>()
    private var contextId: String = contexts.defaultId
    private var saveJob: Job? = null
    /** Restoring a context's windows and adding one must not interleave (the restore replaces [states]). */
    private val lock = Mutex()
    /** The first restore after start is done: a sticky created right at start must come after it, not be closed by it. */
    private val restored = CompletableDeferred<Unit>()

    /** Opens the sticky in the main window (set by Main). */
    var openInMainWindow: (String) -> Unit = {}

    fun start() = scope.launch(Dispatchers.Swing) {
        contexts.activeContextId.map { it ?: contexts.defaultId }.distinctUntilChanged().collect { ctx ->
            try {
                lock.withLock {
                    closeAll(persist = false)
                    contextId = ctx
                    states = load(ctx).toMutableList()
                    for (s in states.toList()) {
                        val sticky = repository.get(s.stickyId)
                        if (sticky == null || sticky.deleted || sticky.contextId != ctx) states.remove(s)
                        // One window that cannot open must not take the others (or new ones) with it.
                        else runCatching { open(s) }.onFailure { states.remove(s) }
                    }
                    save()
                }
            } finally {
                restored.complete(Unit)
            }
        }
    }

    override fun place(stickyId: String) {
        scope.launch(Dispatchers.Swing) {
            restored.await()
            lock.withLock {
                windows[stickyId]?.let { it.toFront(); return@launch }
                val offset = 40 * (states.size % 8)
                val state = StickyWindowState(stickyId, 120 + offset, 120 + offset)
                states.add(state)
                open(state)
                save()
            }
        }
    }

    override fun rescue(stickyId: String) {
        scope.launch(Dispatchers.Swing) {
            restored.await()
            lock.withLock {
                val window = windows[stickyId] ?: return@launch
                // The component listener stores the new bounds.
                centreOn(pointerScreenArea(), window)
                raise(stickyId)
                window.requestFocus()
            }
        }
    }

    /** All desktop stickies of the active context to the middle of the pointer's screen, slightly fanned out (tray). */
    fun rescueAll() {
        scope.launch(Dispatchers.Swing) {
            restored.await()
            lock.withLock {
                val area = pointerScreenArea()
                windows.entries.toList().forEachIndexed { i, (id, window) ->
                    centreOn(area, window, offset = 30 * (i % 8))
                    raise(id)
                }
            }
        }
    }

    /**
     * Brings a rescued window to the front. One on the "Auf dem Desktop" layer would stay below the other windows
     * (behind the main window), so it is put on the normal layer for good.
     */
    private fun raise(id: String) {
        if (layers[id]?.value == X11Hints.Layer.Below) setLayer(id, X11Hints.Layer.Normal)
        windows[id]?.toFront()
    }

    /** The height the content needs (kept as the window's minimum size), the window's own while not yet measured. */
    private fun contentHeightOf(window: ComposeWindow) = window.minimumSize.height.takeIf { it > MinHeight } ?: window.height

    /**
     * Puts [window] at the default width into the middle of [area]; the height follows the content. At the new width the
     * text wraps differently and the window grows or shrinks downwards, so it is centred once more after that.
     */
    private fun centreOn(area: java.awt.Rectangle, window: ComposeWindow, offset: Int = 0) {
        window.bounds = centredIn(area, DefaultWidth, contentHeightOf(window), offset)
        val placed = window.bounds
        scope.launch(Dispatchers.Swing) {
            delay(300.milliseconds)
            // Not if it was moved, resized or closed in the meantime.
            if (!window.isDisplayable || window.x != placed.x || window.y != placed.y || window.width != placed.width) return@launch
            val again = centredIn(area, placed.width, contentHeightOf(window), offset)
            if (again.y != window.y) window.setLocation(again.x, again.y)
        }
    }

    /** The usable area (without panels) of the screen under the pointer. */
    private fun pointerScreenArea(): java.awt.Rectangle {
        val config = runCatching { MouseInfo.getPointerInfo().device.defaultConfiguration }.getOrNull()
            ?: java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration
        val bounds = config.bounds
        val insets = runCatching { java.awt.Toolkit.getDefaultToolkit().getScreenInsets(config) }.getOrNull() ?: java.awt.Insets(0, 0, 0, 0)
        return java.awt.Rectangle(bounds.x + insets.left, bounds.y + insets.top, bounds.width - insets.left - insets.right, bounds.height - insets.top - insets.bottom)
    }

    /** Bounds of a [width]×[height] window in the middle of [area], shrunk to fit if it is larger. */
    private fun centredIn(area: java.awt.Rectangle, width: Int, height: Int, offset: Int = 0): java.awt.Rectangle {
        val w = width.coerceAtMost(area.width)
        val h = height.coerceAtMost(area.height)
        val x = (area.x + (area.width - w) / 2 + offset).coerceIn(area.x, area.x + area.width - w)
        val y = (area.y + (area.height - h) / 2 + offset).coerceIn(area.y, area.y + area.height - h)
        return java.awt.Rectangle(x, y, w, h)
    }

    /**
     * A new empty sticky in the active context, straight onto the desktop under the mouse pointer, ready for typing
     * (global shortcut `notes --new-desktop-sticky`). Taken off the desktop while still empty, it is deleted again.
     */
    fun createOnDesktop() {
        scope.launch {
            contexts.ensureDefaultContext()
            restored.await()
            withContext(Dispatchers.Swing) {
                lock.withLock {
                    // The context of the windows shown, even if a switch is just coming in (the next restore handles it).
                    val id = repository.create(contextId, "")
                    val (x, y) = underPointer(StickyWindowState("", 0, 0))
                    val state = StickyWindowState(id, x, y)
                    states.add(state)
                    open(state, focus = true)
                    save()
                }
            }
        }
    }

    /** Top left corner so the window is centred under the pointer and stays on the pointer's screen. */
    private fun underPointer(size: StickyWindowState): Pair<Int, Int> {
        val pointer = runCatching { MouseInfo.getPointerInfo() }.getOrNull() ?: return 120 to 120
        val screen = pointer.device.defaultConfiguration.bounds
        val x = (pointer.location.x - size.width / 2).coerceIn(screen.x, screen.x + screen.width - size.width)
        val y = (pointer.location.y - 18).coerceIn(screen.y, screen.y + screen.height - size.height)
        return x to y
    }

    private fun open(state: StickyWindowState, focus: Boolean = false) {
        val window = ComposeWindow()
        val layer = MutableStateFlow(state.layer).also { layers[state.stickyId] = it }
        window.isUndecorated = true
        window.title = "Sticky"
        window.type = java.awt.Window.Type.NORMAL
        window.isAlwaysOnTop = state.layer == X11Hints.Layer.Above
        // Raised to the content's height once it is measured (StickyWindowContent); until then it already keeps the
        // window manager from shrinking the window to nothing (and repairs a saved state with such a size).
        window.minimumSize = java.awt.Dimension(MinWidth, MinHeight)
        window.setBounds(state.x, state.y, state.width.coerceAtLeast(MinWidth), state.height.coerceAtLeast(MinHeight))
        window.setContent {
            val family by font.family.collectAsState()
            NotesTheme {
                CompositionLocalProvider(LocalStickyFont provides family) { StickyWindowContent(
                    stickyId = state.stickyId,
                    window = window,
                    layerState = layer,
                    focus = focus,
                    repository = repository,
                    onLayer = { setLayer(state.stickyId, it) },
                    onClose = { text -> close(state.stickyId, text) },
                    onOpenInMain = { openInMainWindow(state.stickyId) },
                    onGone = { close(state.stickyId) },
                ) }
            }
        }
        // Peer (X window) exists after addNotify: set EWMH hints before the window is mapped.
        window.addNotify()
        X11Hints.prepare(window, state.layer, wmClass = "notes-sticky", role = "notes-sticky")
        window.isVisible = true
        // Some WMs (Muffin) take skip-taskbar/sticky from the pre-map property but the layer only via client message.
        X11Hints.reassert(window)
        // The current layer, not the one at opening: a rescue within the delay must not be undone.
        if (state.layer != X11Hints.Layer.Normal) scope.launch(Dispatchers.Swing) {
            delay(200.milliseconds)
            if (windows[state.stickyId] === window) X11Hints.setLayer(window, layer.value)
        }
        if (focus) { window.toFront(); window.requestFocus() }
        window.addComponentListener(object : ComponentAdapter() {
            override fun componentMoved(e: ComponentEvent) = boundsChanged(state.stickyId, window)
            override fun componentResized(e: ComponentEvent) = boundsChanged(state.stickyId, window)
        })
        windows[state.stickyId] = window
        desktopIds.value = windows.keys.toSet()
    }

    private fun boundsChanged(id: String, window: ComposeWindow) {
        val i = states.indexOfFirst { it.stickyId == id }
        if (i < 0) return
        states[i] = states[i].copy(x = window.x, y = window.y, width = window.width, height = window.height)
        save()
    }

    private fun setLayer(id: String, layer: X11Hints.Layer) {
        val window = windows[id] ?: return
        window.isAlwaysOnTop = layer == X11Hints.Layer.Above
        X11Hints.setLayer(window, layer)
        layers[id]?.value = layer
        val i = states.indexOfFirst { it.stickyId == id }
        if (i >= 0) states[i] = states[i].copy(layer = layer)
        save()
    }

    /**
     * Takes the sticky off the desktop; the sticky itself stays. [text]: what the window's editor holds, saved first
     * (the autosave waits a moment), and if it is blank the sticky is deleted.
     */
    fun close(id: String, text: String? = null) {
        scope.launch(Dispatchers.Swing) {
            windows.remove(id)?.dispose()
            layers.remove(id)
            desktopIds.value = windows.keys.toSet()
            states.removeAll { it.stickyId == id }
            save()
            if (text != null) scope.launch {
                val sticky = repository.get(id) ?: return@launch
                if (sticky.deleted) return@launch
                if (text.isBlank()) repository.delete(id)
                else if (text != sticky.text) repository.update(id, text, sticky.color, sticky.pinned)
            }
        }
    }

    private fun closeAll(persist: Boolean) {
        windows.values.forEach { it.dispose() }
        windows.clear()
        layers.clear()
        desktopIds.value = emptySet()
        if (persist) save()
    }

    /** Throttled write of the window states of the current context. */
    private fun save() {
        val ctx = contextId
        val snapshot = states.toList()
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(300.milliseconds)
            settings.put(LocalSetting(key(ctx), json.encodeToString(ListSerializer(StickyWindowState.serializer()), snapshot)))
        }
    }

    private suspend fun load(ctx: String): List<StickyWindowState> =
        settings.get(key(ctx))?.let { runCatching { json.decodeFromString(ListSerializer(StickyWindowState.serializer()), it) }.getOrNull() } ?: emptyList()

    private fun key(ctx: String) = "desktop.stickyWindows.$ctx"
}

@OptIn(ExperimentalComposeUiApi::class, FlowPreview::class)
@Composable
private fun StickyWindowContent(
    stickyId: String,
    window: ComposeWindow,
    layerState: StateFlow<X11Hints.Layer>,
    focus: Boolean,
    repository: StickyRepository,
    onLayer: (X11Hints.Layer) -> Unit,
    onClose: (text: String) -> Unit,
    onOpenInMain: () -> Unit,
    onGone: () -> Unit,
) {
    val sticky by remember { repository.observe(stickyId, Unit) }.collectAsState(null)
    var loaded by remember { mutableStateOf<Sticky?>(null) }
    var text by remember { mutableStateOf("") }
    var hovered by remember { mutableStateOf(false) }
    var colorMenu by remember { mutableStateOf(false) }
    var layerMenu by remember { mutableStateOf(false) }
    var moreMenu by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    // Autosave and delete one after the other: a save that comes after the delete would bring the sticky back.
    val writes = remember { Mutex() }
    var deleting by remember { mutableStateOf(false) }
    val layer by layerState.collectAsState()
    val focusRequester = remember { FocusRequester() }
    // The field's cursor and composition; replaced by the end of the text when the text changes elsewhere.
    var editorValue by remember { mutableStateOf(TextFieldValue()) }
    val value = if (editorValue.text == text) editorValue else TextFieldValue(text, TextRange(text.length))
    val images = rememberImageInsertion(value, { editorValue = it; text = it.text }) { java.awt.Toolkit.getDefaultToolkit().beep() }
    var editing by remember { mutableStateOf(focus) }
    var hadFocus by remember { mutableStateOf(false) }

    // Initial load + live updates from sync (unless the user is typing the same text).
    LaunchedEffect(Unit) {
        repository.observe(stickyId, Unit).collect { s ->
            if (s == null || s.deleted) { onGone(); return@collect }
            // Changed elsewhere (sync, main window)? Take it over; own saves come back identical and change nothing.
            val prev = loaded
            if (prev == null || s.text != prev.text) text = s.text
            loaded = s
        }
    }
    // Autosave while typing.
    LaunchedEffect(Unit) {
        snapshotFlow { text }.drop(1).debounce(600.milliseconds).collect { t ->
            writes.withLock {
                if (deleting) return@withLock
                val s = repository.get(stickyId) ?: return@withLock
                if (t != s.text) repository.update(stickyId, t, s.color, s.pinned)
            }
        }
    }
    LaunchedEffect(sticky?.text) {
        window.title = "Sticky: " + Markdown.toPlainText(sticky?.text.orEmpty()).lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().trim().take(40)
    }

    // The window is as tall as its content (at least one line), up to the bottom of its screen; beyond that it scrolls.
    val density = LocalDensity.current
    // Recomputed on every move (x too: another screen can have another height or panel) and once the window is shown:
    // before it is mapped, AWT may still report the default screen.
    var screenCheck by remember { mutableStateOf(0) }
    // Resized from outside (window manager): checked against the content's height below.
    var resized by remember { mutableStateOf(0) }
    DisposableEffect(window) {
        val listener = object : ComponentAdapter() {
            override fun componentMoved(e: ComponentEvent) { screenCheck++ }
            override fun componentShown(e: ComponentEvent) { screenCheck++ }
            override fun componentResized(e: ComponentEvent) { resized++ }
        }
        window.addComponentListener(listener)
        onDispose { window.removeComponentListener(listener) }
    }
    LaunchedEffect(Unit) { delay(300.milliseconds); screenCheck++ }
    val maxHeight = remember(screenCheck) { availableHeight(window).dp }
    var contentHeight by remember { mutableStateOf(0) }
    // Clicked into the rendered view: keeps that height while editing, so the window does not
    // collapse away under the pointer (with focus follows mouse it would lose the focus and flip back and forth).
    var editFloor by remember { mutableStateOf(0) }
    LaunchedEffect(editing) { if (!editing) editFloor = 0 }
    // The menus are drawn inside the window: while one is open, it gets room for them.
    val menuOpen = colorMenu || layerMenu || moreMenu
    // That height is also the window's minimum size: the window manager (Alt+drag, edges) cannot make the window smaller
    // than its content, and if it does anyway, the window gets its height back right away.
    var applied by remember { mutableStateOf(0) }
    var corrections by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    LaunchedEffect(contentHeight, editFloor, menuOpen) {
        // Menu room only down to the bottom of the screen (the menu then opens upwards or shifts inside the window).
        val h = maxOf(contentHeight, editFloor, if (menuOpen) minOf(MenuRoom, availableHeight(window)) else 0)
        if (h <= 0) return@LaunchedEffect
        // Minimum first: AWT holds setSize to it, so a shrinking content has to lower it before the size.
        window.minimumSize = java.awt.Dimension(MinWidth, h)
        if (h != window.height || window.width < MinWidth) window.setSize(window.width.coerceAtLeast(MinWidth), h)
        applied = h
        corrections = 0
    }
    LaunchedEffect(resized) {
        // Only too small is corrected, and only a few times in a row: a window manager that insists on its size (tiling)
        // would otherwise answer each correction with the next resize. A new content height allows it again.
        if (applied > 0 && (window.height < applied || window.width < MinWidth)) {
            if (corrections++ < MaxCorrections) window.setSize(window.width.coerceAtLeast(MinWidth), maxOf(window.height, applied))
        } else corrections = 0
    }

    val s = sticky ?: return
    StickyPaper(
        color = s.color,
        fold = 0.dp,
        elevation = 0.dp,
        modifier = Modifier.fillMaxSize()
            .onPointerEvent(PointerEventType.Enter) { hovered = true }
            .onPointerEvent(PointerEventType.Exit) { hovered = false },
    ) {
    Column(
        Modifier.fillMaxWidth().wrapContentHeight(Alignment.Top, unbounded = true)
            // Compose pixels → AWT units (the same as dp: Compose's density is the window's scale).
            .onSizeChanged { contentHeight = ceil(it.height / density.density).toInt() },
    ) {
        // Drag bar (moves the window) + tools, visible on hover.
        Row(
            Modifier.fillMaxWidth().height(BarHeight).moveWindow(window).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Spacer(Modifier.weight(1f))
            if (hovered || colorMenu || layerMenu || moreMenu) {
                Box {
                    ToolButton(Icons.Outlined.Palette, "Farbe", { colorMenu = true }, tint = NoteColors.text, size = 32.dp, iconSize = 18.dp)
                    DropdownMenu(colorMenu, { colorMenu = false }) {
                        ColorRow(s.color, { c -> colorMenu = false; scope.launch { repository.setColor(stickyId, c) } },
                            modifier = Modifier.padding(horizontal = 8.dp).widthIn(max = 48.dp * 7))
                    }
                }
                Box {
                    ToolButton(layerIcon(layer), "Ebene: ${layerLabel(layer)}", { layerMenu = true }, tint = NoteColors.text, size = 32.dp, iconSize = 18.dp)
                    DropdownMenu(layerMenu, { layerMenu = false }) {
                        for (l in listOf(X11Hints.Layer.Above, X11Hints.Layer.Normal, X11Hints.Layer.Below)) DropdownMenuItem(
                            text = { Text(layerLabel(l)) },
                            leadingIcon = { Icon(layerIcon(l), null) },
                            trailingIcon = { if (l == layer) Icon(Icons.Filled.Check, "aktiv") },
                            onClick = { layerMenu = false; onLayer(l) },
                        )
                    }
                }
                ToolButton(Icons.Outlined.OpenInNew, "Im Hauptfenster öffnen", onOpenInMain, tint = NoteColors.text, size = 32.dp, iconSize = 18.dp)
                ToolButton(Icons.Outlined.MoveToInbox, "Vom Desktop nehmen", { if (loaded != null) onClose(text) else onGone() }, tint = NoteColors.text, size = 32.dp, iconSize = 18.dp)
                Box {
                    ToolButton(Icons.Filled.MoreVert, "Mehr", { moreMenu = true }, tint = NoteColors.text, size = 32.dp, iconSize = 18.dp)
                    DropdownMenu(moreMenu, { moreMenu = false }) {
                        DropdownMenuItem(
                            text = { Text(if (s.pinned) "Lösen" else "Anpinnen") },
                            leadingIcon = { Icon(if (s.pinned) Icons.Filled.PushPin else Icons.Outlined.PushPin, null) },
                            onClick = { moreMenu = false; scope.launch { repository.setPinned(stickyId, !s.pinned) } },
                        )
                        DropdownMenuItem(
                            text = { Text("Löschen") },
                            leadingIcon = { Icon(Icons.Outlined.Delete, null) },
                            // Into the trash (30 days, restorable there); the window closes once the sticky is gone (onGone).
                            onClick = {
                                moreMenu = false
                                scope.launch {
                                    writes.withLock {
                                        deleting = true
                                        runCatching {
                                            // What was typed last goes along, so restoring brings it back (not before the text is loaded).
                                            if (loaded != null) repository.get(stickyId)?.let { if (!it.deleted && text != it.text) repository.update(stickyId, text, it.color, it.pinned) }
                                            repository.delete(stickyId)
                                        }.onFailure { deleting = false }
                                    }
                                }
                            },
                        )
                    }
                }
            }
        }
        val style = TextStyle(color = NoteColors.text, fontSize = 14.sp, fontFamily = LocalStickyFont.current ?: MaterialTheme.typography.bodyMedium.fontFamily)
        // Text field: scrolls itself once it hits the limit (and keeps the cursor in view).
        val content = Modifier.fillMaxWidth().heightIn(max = (maxHeight - BarHeight - GripHeight).coerceAtLeast(MinContent))
        if (!editing && text.isNotBlank()) {
            // Shown rendered (markup removed, lists with bullets, links clickable) until clicked, then the Markdown
            // source with live highlighting. An empty sticky has nothing to render: straight to the editor.
            Box(
                content.verticalScroll(rememberScrollState())
                    .clickable(remember { MutableInteractionSource() }, indication = null, onClickLabel = "Bearbeiten") {
                        editorValue = TextFieldValue(text, TextRange(text.length)); editFloor = window.height; editing = true
                    }
                    .padding(horizontal = 12.dp, vertical = 2.dp),
            ) {
                CompositionLocalProvider(LocalContentColor provides NoteColors.text) {
                    // A click on the text puts the cursor there in the source; elsewhere (images, empty room) at the end.
                    MarkdownContent(text, style = style, imageMaxHeight = 600.dp, onTextClick = { at ->
                        editorValue = TextFieldValue(text, TextRange(at.coerceIn(0, text.length)))
                        editFloor = window.height
                        editing = true
                    })
                }
            }
        } else BasicTextField(
            value, { editorValue = it; text = it.text },
            textStyle = style,
            cursorBrush = SolidColor(NoteColors.text),
            visualTransformation = MarkdownHighlight,
            modifier = content.padding(horizontal = 12.dp, vertical = 2.dp).focusRequester(focusRequester)
                .pasteImages(images.paste)
                // Back to the rendered view once the focus has left (not on the first, unfocused report).
                .onFocusChanged { if (it.isFocused) { hadFocus = true; editing = true } else if (hadFocus) { hadFocus = false; editing = false } },
        )
        LaunchedEffect(editing) { if (editing) runCatching { focusRequester.requestFocus() } }
        // The field keeps its focus when the window loses it: back to the rendered view with the window.
        val windowFocused = LocalWindowInfo.current.isWindowFocused
        // Only once the window had the focus: a sticky opened for editing keeps its editor until then.
        var windowHadFocus by remember { mutableStateOf(false) }
        // Back in the window with the field still focused (no focus event then): editing again.
        LaunchedEffect(windowFocused) {
            if (windowFocused) { windowHadFocus = true; if (hadFocus) editing = true } else if (windowHadFocus) editing = false
        }
        Box(Modifier.fillMaxWidth().height(GripHeight)) {
            // Only the width: the height follows the content.
            Box(Modifier.align(Alignment.BottomEnd).size(GripHeight).resizeWindow(window).pointerHoverIcon(PointerIcon(java.awt.Cursor(java.awt.Cursor.E_RESIZE_CURSOR)))) {
                if (hovered) ResizeGrip(Modifier.fillMaxSize().padding(3.dp))
            }
        }
    }
    }
}

private const val DefaultWidth = 260
private const val MinWidth = 140
/** Minimum height before the content is measured: bar + one line + grip. */
private const val MinHeight = 36 + 20 + 16
/** Corrections of a too small window in a row before the window manager is left its size. */
private const val MaxCorrections = 3
private val BarHeight = 36.dp
private val GripHeight = 16.dp
private val MinContent = 40.dp
/** Window height while a menu of the bar is open (bar + the longest menu, the layer menu with three entries). */
private const val MenuRoom = 36 + 8 + 3 * 48 + 8 + 16

/** From the window's top edge to the bottom of the usable area (without panels) of its screen, in AWT units. */
private fun availableHeight(window: ComposeWindow): Int = runCatching {
    val config = window.graphicsConfiguration
    val screen = config.bounds
    val insets = java.awt.Toolkit.getDefaultToolkit().getScreenInsets(config)
    screen.y + screen.height - insets.bottom - window.y
}.getOrDefault(600).coerceAtLeast(120)

private fun layerLabel(l: X11Hints.Layer) = when (l) { X11Hints.Layer.Normal -> "Normal"; X11Hints.Layer.Above -> "Immer oben"; X11Hints.Layer.Below -> "Auf dem Desktop" }

private fun layerIcon(l: X11Hints.Layer) = when (l) {
    X11Hints.Layer.Above -> Icons.Filled.VerticalAlignTop
    X11Hints.Layer.Below -> Icons.Filled.VerticalAlignBottom
    X11Hints.Layer.Normal -> Icons.Filled.Layers
}

/** Three short diagonal strokes in the bottom right corner. */
@Composable
private fun ResizeGrip(modifier: Modifier) = Canvas(modifier) {
    val c = NoteColors.text.copy(alpha = .45f)
    val w = size.width; val h = size.height
    for (f in listOf(1f, .66f, .33f)) drawLine(c, Offset(w * (1 - f), h), Offset(w, h * (1 - f)), strokeWidth = 1.2f.dp.toPx())
}

/** Moves an undecorated window with the mouse (absolute screen coordinates – no jitter). */
private fun Modifier.moveWindow(window: ComposeWindow) = pointerInput(Unit) {
    var start = Point(); var origin = Point()
    detectDragGestures(onDragStart = { start = MouseInfo.getPointerInfo().location; origin = window.location }) { change, _ ->
        change.consume()
        val now = MouseInfo.getPointerInfo().location
        window.setLocation(origin.x + now.x - start.x, origin.y + now.y - start.y)
    }
}

private fun Modifier.resizeWindow(window: ComposeWindow) = pointerInput(Unit) {
    var start = Point(); var width = 0
    detectDragGestures(onDragStart = { start = MouseInfo.getPointerInfo().location; width = window.width }) { change, _ ->
        change.consume()
        val now = MouseInfo.getPointerInfo().location
        window.setSize((width + now.x - start.x).coerceAtLeast(MinWidth), window.height)
    }
}

private object Dispatchers {
    val Swing get() = kotlinx.coroutines.Dispatchers.Swing
}

