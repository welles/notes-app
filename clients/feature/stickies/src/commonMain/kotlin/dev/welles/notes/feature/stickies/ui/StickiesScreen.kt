package dev.welles.notes.feature.stickies.ui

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
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DriveFileMove
import androidx.compose.material.icons.outlined.PictureInPictureAlt
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.StickyNote2
import androidx.compose.material.icons.outlined.Transform
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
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
import dev.welles.notes.core.ui.markdownAnnotated
import dev.welles.notes.core.ui.touchFirst
import dev.welles.notes.feature.stickies.StickyDesktopPlacement
import dev.welles.notes.feature.stickies.data.STICKY_TYPE
import dev.welles.notes.feature.stickies.data.Sticky
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.compose.getKoin
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyGridState

private const val PIN_ZONE = "pin-zone"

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
    LaunchedEffect(stickies) { settling = false }
    val contexts by vm.contextList.collectAsStateCompat()
    val snackbar = LocalSnackbar.current
    val scope = rememberCoroutineScope()

    // Local order while dragging; stored on drop.
    var items by remember { mutableStateOf(emptyList<Sticky>()) }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(stickies, dragging) { if (!dragging) items = stickies.orEmpty() }

    // Opened from the board: local state, so the board keeps its scroll position.
    // Opened via route (widget, desktop window): closing goes back.
    var editing by remember { mutableStateOf<EditRequest?>(null) }
    var moving by remember { mutableStateOf<Sticky?>(null) }
    var converting by remember { mutableStateOf<Pair<Sticky, CaptureTarget>?>(null) }
    val desktop: StickyDesktopPlacement? = getKoin().getOrNull()
    val convertTargets = if (vm.targets.conversionAvailable) vm.targets.all.filter { it.entityType != STICKY_TYPE } else emptyList()

    fun show(message: String, undo: (() -> Unit)? = null) = scope.launch {
        snackbar.currentSnackbarData?.dismiss()
        val r = snackbar.showSnackbar(message, actionLabel = undo?.let { "Rückgängig" }, duration = SnackbarDuration.Short)
        if (r == SnackbarResult.ActionPerformed) undo?.invoke()
    }

    fun delete(s: Sticky) {
        vm.delete(s)
        show("Post-it gelöscht") { vm.restore(s.id) }
    }

    val gridState = rememberLazyGridState()
    val reorderState = rememberReorderableLazyGridState(gridState) { from, to ->
        val fromIdx = items.indexOfFirst { it.id == from.key }
        if (fromIdx < 0) return@rememberReorderableLazyGridState
        if ((to.key as? String)?.startsWith(PIN_ZONE) == true) {
            // Dropped on the empty "Angepinnt" zone: becomes the first pinned post-it.
            val moved = items[fromIdx].copy(pinned = true)
            items = items.toMutableList().apply { removeAt(fromIdx); add(0, moved) }
            return@rememberReorderableLazyGridState
        }
        val toIdx = items.indexOfFirst { it.id == to.key }
        if (toIdx < 0) return@rememberReorderableLazyGridState
        // Across the section boundary the post-it takes the section of its new neighbour (pins or unpins).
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

    val list = stickies
    if (list == null) return
    // While dragging the local order, otherwise always the latest data (no stale first frame).
    val shown = if (dragging || settling) items else list
    val pinned = shown.filter { it.pinned }
    val others = shown.filter { !it.pinned }

    fun startDrag() {
        val now = latest ?: return
        items = now
        dragging = true
        // The empty "Angepinnt" zone appears above the first card: keep it in view.
        if (now.none { it.pinned } && gridState.firstVisibleItemIndex == 0) gridState.requestScrollToItem(0)
    }

    val board = @Composable {
        if (shown.isEmpty()) EmptyState(Icons.Outlined.StickyNote2, "Keine Post-its")
        else BoxWithConstraints(Modifier.fillMaxSize()) {
            // Width classes: compact < 600, medium < 840, wide.
            val (gutter, gap, card) = when {
                maxWidth < 600.dp -> Triple(12.dp, 12.dp, 160.dp)
                maxWidth < 840.dp -> Triple(16.dp, 16.dp, 200.dp)
                else -> Triple(24.dp, 16.dp, 220.dp)
            }
            // Same count as GridCells.Adaptive.
            val columns = ((maxWidth - gutter * 2 + gap) / (card + gap)).toInt().coerceAtLeast(1)
            LazyVerticalGrid(
                columns = GridCells.Adaptive(card),
                state = gridState,
                contentPadding = PaddingValues(gutter, gutter, gutter, 96.dp),
                horizontalArrangement = Arrangement.spacedBy(gap),
                verticalArrangement = Arrangement.spacedBy(gap),
                modifier = Modifier.fillMaxSize(),
            ) {
                val showHeaders = pinned.isNotEmpty() || dragging
                if (showHeaders) item(key = "header-pinned", span = { GridItemSpan(maxLineSpan) }) { SectionLabel("Angepinnt", Modifier.padding(top = 4.dp)) }
                // One target per column: the library moves to an item only when the dragged card covers its centre.
                if (pinned.isEmpty() && dragging) items(columns, key = { "$PIN_ZONE-$it" }) { i ->
                    ReorderableItem(reorderState, key = "$PIN_ZONE-$i") {
                        Box(
                            Modifier.fillMaxWidth().height(72.dp)
                                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(8.dp)),
                            contentAlignment = Alignment.Center,
                        ) { Icon(Icons.Outlined.PushPin, "Hier anpinnen", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
                for ((label, section) in listOf("Angepinnt" to pinned, "Weitere" to others)) {
                    if (label == "Weitere" && showHeaders && others.isNotEmpty()) item(key = "header-others", span = { GridItemSpan(maxLineSpan) }) {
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
                            )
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
            show("Post-it verschoben") { vm.moveToContext(s.copy(contextId = target), s.contextId) }
        }, onDismiss = { moving = null })
    }
    converting?.let { (s, target) ->
        AlertDialog(
            onDismissRequest = { converting = null },
            title = { Text("In ${target.displayName} umwandeln") },
            text = { Text("Post-it danach löschen?") },
            confirmButton = { TextButton(onClick = { vm.convert(s, target.key, true); converting = null }) { Text("Umwandeln & löschen") } },
            dismissButton = { TextButton(onClick = { vm.convert(s, target.key, false); converting = null }) { Text("Umwandeln & behalten") } },
        )
    }
    if (routeEdit != null) key(routeEdit) { StickyEditorDialog(routeEdit.id, onClose = navigator::back) }
    else editing?.let { e -> key(e) { StickyEditorDialog(e.id, onClose = { editing = null }) } }
}

/** Which post-it the editor shows; [id] null = a new one. */
data class EditRequest(val id: String?)

/**
 * A post-it on the board. The whole card opens it (tap, Enter); Entf deletes. Pin shows when pinned; with a mouse
 * pin and ⋮ appear on hover, on touch ⋮ stays visible (48 dp).
 * Menu: colour row · Anpinnen/Lösen · In Kontext verschieben … · Auf den Desktop legen · Umwandeln in … · Löschen.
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
            .clickable(interaction, indication = null, role = Role.Button, onClickLabel = "Öffnen", onClick = onOpen)
            .onKeyEvent {
                if (it.type == KeyEventType.KeyDown && it.key == Key.Delete) { onDelete(); true } else false
            },
    ) {
        CompositionLocalProvider(LocalContentColor provides NoteColors.text) {
            val text = remember(sticky.text) { markdownAnnotated(sticky.text) }
            Column(Modifier.padding(start = 14.dp, top = 14.dp, end = 14.dp, bottom = 48.dp)) {
                if (text.isNotEmpty()) Text(text, style = MaterialTheme.typography.bodyMedium, maxLines = 12, overflow = TextOverflow.Ellipsis)
            }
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
                            text = { Text("Auf den Desktop legen") }, leadingIcon = { Icon(Icons.Outlined.PictureInPictureAlt, null) },
                            onClick = { menu = false; onPlaceOnDesktop() },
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
