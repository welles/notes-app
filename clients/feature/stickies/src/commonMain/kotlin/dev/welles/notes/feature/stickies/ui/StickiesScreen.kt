package dev.welles.notes.feature.stickies.ui

import dev.welles.notes.feature.stickies.StickiesAppIcon
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.CenterFocusStrong
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DriveFileMove
import androidx.compose.material.icons.outlined.PictureInPictureAlt
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Transform
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.welles.notes.core.data.CaptureTarget
import dev.welles.notes.core.sync.SyncController
import dev.welles.notes.core.sync.SyncStatus
import dev.welles.notes.core.ui.ColorRow
import dev.welles.notes.core.ui.EmptyState
import dev.welles.notes.core.ui.LocalSnackbar
import dev.welles.notes.core.ui.MoveToContextDialog
import dev.welles.notes.core.ui.Navigator
import dev.welles.notes.core.ui.NoteColors
import dev.welles.notes.core.ui.SectionLabel
import dev.welles.notes.core.ui.ToolButton
import dev.welles.notes.core.ui.collectAsStateCompat
import dev.welles.notes.core.ui.MarkdownContent
import dev.welles.notes.core.ui.touchFirst
import dev.welles.notes.feature.stickies.StickyDesktopPlacement
import dev.welles.notes.feature.stickies.data.STICKY_TYPE
import dev.welles.notes.feature.stickies.data.Sticky
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.compose.getKoin
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyGridState


@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StickiesScreen(navigator: Navigator, routeEdit: EditRequest? = null) {
    val vm: StickiesViewModel = koinViewModel()
    val sync: SyncController = koinInject()
    val stickies by vm.stickies.collectAsStateCompat()
    // The library keeps the drag callbacks of a card's first pointer event: they must read the data at drag time.
    val latest by rememberUpdatedState(stickies)
    // After a drop the local order stays until the database has the new one (no snap back).
    var settling by remember { mutableStateOf(false) }
    val contexts by vm.contextList.collectAsStateCompat()
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()

    // Local order while dragging; stored on drop.
    var items by remember { mutableStateOf(emptyList<Sticky>()) }
    var dragging by remember { mutableStateOf(false) }
    // Keyed only on the data: ending a drag must not put the old order back before the new one arrives.
    LaunchedEffect(stickies) { if (!dragging) items = stickies.orEmpty(); settling = false }
    // A drop that writes nothing visible (or fails) never emits: show the data again after a moment.
    LaunchedEffect(settling) { if (settling) { delay(2_000); if (!dragging) items = stickies.orEmpty(); settling = false } }

    // Opened from the board: local state, so the board keeps its scroll position.
    // Opened via route (widget, desktop window): closing goes back.
    var editing by remember { mutableStateOf<EditRequest?>(null) }
    var moving by remember { mutableStateOf<Sticky?>(null) }
    var converting by remember { mutableStateOf<Pair<Sticky, CaptureTarget>?>(null) }
    val desktop: StickyDesktopPlacement? = getKoin().getOrNull()
    val onDesktop by (desktop?.onDesktop ?: noneOnDesktop).collectAsStateCompat()
    // Desktop client only: just the stickies that lie on the desktop.
    var desktopOnly by remember { mutableStateOf(false) }
    val convertTargets = if (vm.targets.conversionAvailable) vm.targets.all.filter { it.entityType != STICKY_TYPE } else emptyList()

    fun show(message: String, undo: (() -> Unit)? = null) = scope.launch {
        snackbar.currentSnackbarData?.dismiss()
        val r = snackbar.showSnackbar(message, actionLabel = undo?.let { "Rückgängig" }, duration = SnackbarDuration.Short)
        if (r == SnackbarResult.ActionPerformed) undo?.invoke()
    }

    fun delete(s: Sticky) {
        vm.delete(s)
        show("Sticky gelöscht") { vm.restore(s.id) }
    }

    val gridState = rememberLazyGridState()
    val reorderState = rememberReorderableLazyGridState(gridState) { from, to ->
        val fromIdx = items.indexOfFirst { it.id == from.key }
        if (fromIdx < 0) return@rememberReorderableLazyGridState
        val toIdx = items.indexOfFirst { it.id == to.key }
        if (toIdx < 0) return@rememberReorderableLazyGridState
        // Across the section boundary the sticky takes the section of its new neighbour (pins or unpins).
        val moved = items[fromIdx].copy(pinned = items[toIdx].pinned)
        items = items.toMutableList().apply { removeAt(fromIdx); add(toIdx, moved) }
    }

    // Pull-to-refresh: Android only, and the indicator only follows the user's own pull.
    var refreshing by remember { mutableStateOf(false) }
    fun refresh() = scope.launch {
        refreshing = true
        sync.requestSync()
        withTimeoutOrNull(1_000) { sync.state.first { it.status == SyncStatus.Syncing } }
        withTimeoutOrNull(30_000) { sync.state.first { it.status != SyncStatus.Syncing } }
        delay(200)
        refreshing = false
    }

    // Opened from a widget or desktop window: one call site, so loading the board does not recreate the editor.
    if (routeEdit != null) key(routeEdit) { StickyEditorDialog(routeEdit.id, onClose = navigator::back) }
    if (stickies == null) return
    // The filter only hides cards: drags still order within all stickies (items), so positions stay right.
    fun List<Sticky>.filtered() = if (desktopOnly) filter { it.id in onDesktop } else this
    val list = stickies.orEmpty().filtered()
    // While dragging the local order, otherwise always the latest data (no stale first frame).
    val shown = if (dragging || settling) items.filtered() else list
    val pinned = shown.filter { it.pinned }
    val others = shown.filter { !it.pinned }

    fun startDrag() {
        val now = latest ?: return
        items = now
        dragging = true
    }

    val board = @Composable {
      Column(Modifier.fillMaxSize()) {
        // Outside the grid, so it stays to switch off when nothing matches.
        if (desktop != null) FilterChip(
            selected = desktopOnly,
            onClick = { desktopOnly = !desktopOnly },
            label = { Text("Auf dem Desktop") },
            leadingIcon = { Icon(Icons.Outlined.PictureInPictureAlt, null, Modifier.size(18.dp)) },
            modifier = Modifier.padding(start = 16.dp, top = 8.dp),
        )
        if (shown.isEmpty()) EmptyState(StickiesAppIcon, if (desktopOnly) "Keine Stickies auf dem Desktop" else "Keine Stickies", Modifier.weight(1f), tint = Color.Unspecified)
        else BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            // Width classes: compact < 600, medium < 840, wide.
            val (gutter, gap, card) = when {
                maxWidth < 600.dp -> Triple(12.dp, 12.dp, 160.dp)
                maxWidth < 840.dp -> Triple(16.dp, 16.dp, 200.dp)
                else -> Triple(24.dp, 16.dp, 220.dp)
            }
            LazyVerticalGrid(
                columns = GridCells.Adaptive(card),
                state = gridState,
                contentPadding = PaddingValues(gutter, gutter, gutter, 96.dp),
                horizontalArrangement = Arrangement.spacedBy(gap),
                verticalArrangement = Arrangement.spacedBy(gap),
                modifier = Modifier.fillMaxSize(),
            ) {
                // From the stored data, so starting or moving a drag never shifts the board under the pointer.
                // Pinning without pins yet: pin button or menu; afterwards drags move across the sections.
                val showHeaders = list.any { it.pinned }
                if (showHeaders) item(key = "header-pinned", span = { GridItemSpan(maxLineSpan) }) { SectionLabel("Angepinnt", Modifier.padding(top = 4.dp)) }
                for ((label, section) in listOf("Angepinnt" to pinned, "Weitere" to others)) {
                    if (label == "Weitere" && showHeaders && list.any { !it.pinned }) item(key = "header-others", span = { GridItemSpan(maxLineSpan) }) {
                        SectionLabel("Weitere", Modifier.padding(top = 8.dp))
                    }
                    items(section, key = { it.id }) { sticky ->
                        ReorderableItem(reorderState, key = sticky.id) { isDragging ->
                            val onDragStopped = {
                                val list = latest.orEmpty()
                                dragging = false
                                val now = items.firstOrNull { it.id == sticky.id }
                                if (now != null) {
                                    val group = items.filter { it.pinned == now.pinned }
                                    val i = group.indexOfFirst { it.id == now.id }
                                    val original = list.firstOrNull { it.id == now.id } ?: now
                                    val after = group.getOrNull(i - 1)?.id
                                    val before = group.getOrNull(i + 1)?.id
                                    // A long press without moving changes nothing and writes nothing.
                                    val oldGroup = list.filter { it.pinned == original.pinned }
                                    val j = oldGroup.indexOfFirst { it.id == original.id }
                                    val unchanged = original.pinned == now.pinned && oldGroup.getOrNull(j - 1)?.id == after && oldGroup.getOrNull(j + 1)?.id == before
                                    if (!unchanged) { settling = true; vm.drop(original, now.pinned, after, before) }
                                }
                            }
                            StickyCard(
                                sticky = sticky,
                                dragging = isDragging,
                                convertTargets = convertTargets,
                                // Mouse: drag right away; touch: long press.
                                modifier = if (touchFirst) Modifier.longPressDraggableHandle(onDragStarted = { startDrag() }, onDragStopped = { onDragStopped() })
                                else Modifier.draggableHandle(onDragStarted = { startDrag() }, onDragStopped = { onDragStopped() }),
                                onOpen = { editing = EditRequest(sticky.id) },
                                onPin = { vm.setPinned(sticky, !sticky.pinned) },
                                onColor = { vm.setColor(sticky, it) },
                                onMove = if (contexts.size > 1) ({ moving = sticky }) else null,
                                onConvert = { converting = sticky to it },
                                onDelete = { delete(sticky) },
                                onPlaceOnDesktop = desktop?.let { d -> { d.place(sticky.id) } },
                                onRescue = desktop?.let { d -> { d.rescue(sticky.id) } },
                                onDesktop = sticky.id in onDesktop,
                            )
                        }
                    }
                }
            }
        }
      }
    }

    if (touchFirst) PullToRefreshBox(isRefreshing = refreshing, onRefresh = { refresh() }, modifier = Modifier.fillMaxSize()) { board() }
    else Box(Modifier.fillMaxSize()) { board() }

    moving?.let { s ->
        MoveToContextDialog(contexts, exclude = s.contextId, onPick = { target ->
            vm.moveToContext(s, target); moving = null
            show("Sticky verschoben") { vm.moveToContext(s.copy(contextId = target), s.contextId) }
        }, onDismiss = { moving = null })
    }
    converting?.let { (s, target) ->
        AlertDialog(
            onDismissRequest = { converting = null },
            title = { Text("In ${target.displayName} umwandeln") },
            text = { Text("Sticky danach löschen?") },
            confirmButton = { TextButton(onClick = { vm.convert(s, target.key, true); converting = null }) { Text("Umwandeln & löschen") } },
            dismissButton = { TextButton(onClick = { vm.convert(s, target.key, false); converting = null }) { Text("Umwandeln & behalten") } },
        )
    }
    if (routeEdit == null) editing?.let { e -> key(e) { StickyEditorDialog(e.id, onClose = { editing = null }) } }
}

/** Without a desktop client nothing lies on the desktop. */
internal val noneOnDesktop: StateFlow<Set<String>> = MutableStateFlow(emptySet())

/** Which sticky the editor shows; [id] null = a new one. */
data class EditRequest(val id: String?)

/**
 * A sticky on the board. The whole card opens it (tap, Enter); Entf deletes. Pin shows when pinned; with a mouse
 * pin and ⋮ appear on hover, on touch ⋮ stays visible (48 dp).
 * Menu: colour row · Anpinnen/Lösen · In Kontext verschieben … · Auf den Desktop legen (zeigen) · Auf diesen Bildschirm holen
 * (only on the desktop) · Umwandeln in … · Löschen.
 */
@Composable
private fun StickyCard(
    sticky: Sticky,
    dragging: Boolean,
    convertTargets: List<CaptureTarget>,
    modifier: Modifier,
    onOpen: () -> Unit,
    onPin: () -> Unit,
    onColor: (String) -> Unit,
    onMove: (() -> Unit)?,
    onConvert: (CaptureTarget) -> Unit,
    onDelete: () -> Unit,
    onPlaceOnDesktop: (() -> Unit)? = null,
    onRescue: (() -> Unit)? = null,
    onDesktop: Boolean = false,
) {
    var menu by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val focused by interaction.collectIsFocusedAsState()
    val showActions = touchFirst || hovered || focused || menu
    StickyPaper(
        color = sticky.color,
        elevation = if (dragging) 12.dp else 3.dp,
        modifier = modifier.fillMaxWidth().heightIn(min = 120.dp)
            .hoverable(interaction)
            // Right click opens the card's menu (mouse).
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val e = awaitPointerEvent()
                        if (e.type == PointerEventType.Press && e.buttons.isSecondaryPressed) {
                            e.changes.forEach { it.consume() }
                            menu = true
                        }
                    }
                }
            }
            .clickable(interaction, indication = null, role = Role.Button, onClickLabel = "Öffnen", onClick = onOpen)
            .onKeyEvent {
                if (it.type == KeyEventType.KeyDown && it.key == Key.Delete) { onDelete(); true } else false
            },
    ) {
        CompositionLocalProvider(LocalContentColor provides NoteColors.text) {
            MarkdownContent(
                sticky.text, Modifier.padding(start = 14.dp, top = 14.dp, end = 14.dp, bottom = 48.dp),
                style = MaterialTheme.typography.bodyMedium.inStickyFont(), maxLines = 12, maxParts = 5, imageMaxHeight = 220.dp,
                maxPreviews = 1, compactPreviews = true,
            )
            // Lies on the desktop: a small mark at the bottom left, always visible.
            if (onDesktop) Icon(
                Icons.Outlined.PictureInPictureAlt, "Auf dem Desktop",
                Modifier.align(Alignment.BottomStart).padding(start = 14.dp, bottom = 10.dp).size(16.dp),
                tint = NoteColors.text.copy(alpha = 0.6f),
            )
            // Leaves the folded corner free.
            Row(Modifier.align(Alignment.BottomEnd).padding(end = 14.dp)) {
                if (sticky.pinned || showActions) ToolButton(
                    if (sticky.pinned) Icons.Filled.PushPin else Icons.Outlined.PushPin, if (sticky.pinned) "Lösen" else "Anpinnen", onPin,
                    iconSize = 20.dp, size = if (touchFirst) 48.dp else 36.dp,
                )
                Box {
                    if (showActions) ToolButton(Icons.Filled.MoreVert, "Mehr", { menu = true }, iconSize = 20.dp, size = if (touchFirst) 48.dp else 36.dp)
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        ColorRow(sticky.color, { onColor(it); menu = false }, modifier = Modifier.padding(horizontal = 8.dp).widthIn(max = 48.dp * 7))
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = { Text(if (sticky.pinned) "Lösen" else "Anpinnen") },
                            leadingIcon = { Icon(if (sticky.pinned) Icons.Filled.PushPin else Icons.Outlined.PushPin, null) },
                            onClick = { menu = false; onPin() },
                        )
                        if (onMove != null) DropdownMenuItem(text = { Text("In Kontext verschieben …") }, leadingIcon = { Icon(Icons.Outlined.DriveFileMove, null) }, onClick = { menu = false; onMove() })
                        if (onPlaceOnDesktop != null) DropdownMenuItem(
                            text = { Text(if (onDesktop) "Auf dem Desktop zeigen" else "Auf den Desktop legen") }, leadingIcon = { Icon(Icons.Outlined.PictureInPictureAlt, null) },
                            onClick = { menu = false; onPlaceOnDesktop() },
                        )
                        if (onDesktop && onRescue != null) DropdownMenuItem(
                            text = { Text("Auf diesen Bildschirm holen") }, leadingIcon = { Icon(Icons.Outlined.CenterFocusStrong, null) },
                            onClick = { menu = false; onRescue() },
                        )
                        for (t in convertTargets) DropdownMenuItem(
                            text = { Text("Umwandeln in ${t.displayName} …") }, leadingIcon = { Icon(Icons.Outlined.Transform, null) }, onClick = { menu = false; onConvert(t) },
                        )
                        DropdownMenuItem(text = { Text("Löschen") }, leadingIcon = { Icon(Icons.Outlined.Delete, null) }, onClick = { menu = false; onDelete() })
                    }
                }
            }
        }
    }
}

const val ROUTE_EDIT = "stickies/edit"
