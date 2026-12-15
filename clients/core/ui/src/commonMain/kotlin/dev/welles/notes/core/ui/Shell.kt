package dev.welles.notes.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Label
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material.icons.outlined.OpenInFull
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.welles.notes.core.data.NotesContext
import dev.welles.notes.core.data.Trash
import dev.welles.notes.core.sync.AppUpdater
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import org.koin.compose.getKoin
import org.koin.compose.viewmodel.koinViewModel

/** Extra actions in the top bar contributed by other core parts (e.g. the status slot). */
interface TopBarAction {
    @Composable
    fun Content(navigator: Navigator)
}

const val ROUTE_SETTINGS = "settings"
const val ROUTE_CONTEXTS = "contexts"

/** Route of a settings page (Verbindung, App, …). */
fun settingsRoute(key: String) = "$ROUTE_SETTINGS/$key"

/**
 * App shell shared by Android and desktop ("Rahmen und Papier", docs/ui.md): top bar with the context chip on the
 * boards and a page title with back arrow on subpages, the accent line of the active context, "Neu", navigation
 * between modules (bar only with more than one module), settings.
 * [captureRequests] opens "Neu" from outside (widget "+", desktop command).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun NotesShell(
    captureRequests: Flow<Unit> = emptyFlow(),
    navigationRequests: Flow<String> = emptyFlow(),
) {
    val koin = getKoin()
    val features = remember { koin.getAll<ClientFeature>().sortedBy { it.key } }
    val topBarActions = remember { koin.getAll<TopBarAction>() }
    val sections = remember { koin.getAll<SettingsSection>().sortedBy { it.order } }
    val trash = remember { koin.get<Trash>() }
    val updater = remember { koin.getOrNull<AppUpdater>() }
    val shell: ShellViewModel = koinViewModel()
    val active by shell.active.collectAsStateCompat()
    val contexts by shell.contextList.collectAsStateCompat()
    val notice by shell.fallbackNotice.collectAsStateCompat()

    val nav = remember { NavStack(features.first().route) }
    val routes = remember { RouteTable().also { t -> features.forEach { it.routes(t) } } }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var capturing by remember { mutableStateOf(false) }
    // The feature whose own "new" editor floats over the current screen.
    var creatingIn by remember { mutableStateOf<ClientFeature?>(null) }
    var creatingText by remember { mutableStateOf("") }

    fun startNew(feature: ClientFeature?, text: String = "") {
        creatingText = text
        if (feature?.creator != null) creatingIn = feature else capturing = true
    }

    // Quick capture from outside (widget "+"): the default target's own editor if it has one.
    val captureFeature = remember { features.firstOrNull { it.key == shell.targets.default.key } }
    // An editor already open stays the only one (e.g. Strg+N while editing).
    LaunchedEffect(Unit) { captureRequests.collect { if (creatingIn == null && !capturing) startNew(captureFeature) } }
    // A module's start screen from outside (widget) starts over there; an editor opened from outside replaces one opened
    // that way before (a second widget tap) instead of stacking.
    LaunchedEffect(Unit) {
        navigationRequests.collect {
            // Also with arguments (e.g. the list with an idea open).
            if (features.any { f -> f.route == routePath(it) }) {
                // Its own editor (e.g. a task from the widget) follows: the module's "new" editor closes (it saves on
                // closing), so the two do not stack.
                creatingIn = null
                nav.resetTo(it)
                return@collect
            }
            if (it == nav.current) return@collect
            if (nav.canGoBack && routePath(it) == routePath(nav.current)) nav.back()
            nav.navigate(it)
        }
    }
    LaunchedEffect(notice) {
        notice?.let {
            snackbar.showSnackbar("Kontext gelöscht · jetzt in ${contexts.firstOrNull { c -> c.isDefault }?.name ?: "Privat"}")
            shell.dismissNotice()
        }
    }

    val state = active
    if (state is ActiveState.NeedsChoice) {
        ContextPickerScreen(contexts, onPick = shell::switchTo, onCreate = shell::createAndSwitch)
        return
    }
    if (state !is ActiveState.Ready) {
        Surface(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        }
        return
    }
    val activeContext = state.context

    BackHandler(enabled = nav.canGoBack) { nav.back() }
    val path = routePath(nav.current)
    val currentFeature = features.firstOrNull { it.route == path }
    val section = if (path.startsWith("$ROUTE_SETTINGS/")) sections.firstOrNull { settingsRoute(it.key) == path } else null
    val pageTitle = when {
        path == ROUTE_SETTINGS -> "Einstellungen"
        path == ROUTE_CONTEXTS -> "Kontexte"
        path == ROUTE_TRASH -> "Papierkorb"
        section != null -> section.title
        else -> null
    }

    CompositionLocalProvider(LocalSnackbar provides snackbar, LocalActiveContext provides activeContext, LocalAppScope provides scope) {
      BoxWithConstraints(Modifier.fillMaxSize()) {
        // Wide windows with a mouse: a capture row in the top bar replaces the FAB.
        val ownQuickAdd = currentFeature?.ownQuickAdd == true
        val captureRow = !touchFirst && maxWidth >= 840.dp && currentFeature != null && !ownQuickAdd
        Scaffold(
            topBar = {
                Column {
                    TopAppBar(
                        navigationIcon = {
                            if (nav.canGoBack) ToolButton(Icons.AutoMirrored.Filled.ArrowBack, "Zurück", nav::back)
                        },
                        title = {
                            if (pageTitle != null) Text(pageTitle, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            else Row(verticalAlignment = Alignment.CenterVertically) {
                                ContextChip(activeContext, contexts, onSwitch = { id ->
                                    shell.switchTo(id)
                                    contexts.firstOrNull { it.id == id }?.let { c -> scope.launch { snackbar.currentSnackbarData?.dismiss(); snackbar.showSnackbar(c.name) } }
                                }, onManage = { nav.navigate(ROUTE_CONTEXTS) })
                                if (captureRow) Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                                    CaptureRow(
                                        onCapture = { text ->
                                            shell.capture(text) {
                                                scope.launch { snackbar.currentSnackbarData?.dismiss(); snackbar.showSnackbar("${shell.targets.default.displayName} angelegt") }
                                            }
                                        },
                                        onExpand = { text -> startNew(currentFeature, text) },
                                        modifier = Modifier.padding(horizontal = 16.dp).widthIn(max = 560.dp).fillMaxWidth(),
                                    )
                                }
                            }
                        },
                        actions = {
                            currentFeature?.TopBarActions(nav)
                            topBarActions.forEach { it.Content(nav) }
                            if (currentFeature != null && trash.available) ToolButton(Icons.Outlined.Delete, "Papierkorb", { nav.navigate(ROUTE_TRASH) })
                            if (pageTitle == null) ToolButton(Icons.Outlined.Settings, "Einstellungen", { nav.navigate(ROUTE_SETTINGS) })
                        },
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    )
                    // Accent line of the active context: the frame shows where you are.
                    Box(Modifier.fillMaxWidth().height(3.dp).background(NoteColors.accent(activeContext.color)))
                }
            },
            floatingActionButton = {
                if (currentFeature != null && !captureRow && !ownQuickAdd) FloatingActionButton(onClick = { startNew(currentFeature) }) { Icon(Icons.Filled.Add, "Neu") }
            },
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = {
                if (features.size > 1) NavigationBar {
                    for (f in features) NavigationBarItem(
                        selected = path == f.route,
                        onClick = { nav.resetTo(f.route) },
                        icon = { Icon(f.icon, null, tint = Color.Unspecified) },
                        label = { Text(f.title) },
                    )
                }
            },
        ) { padding ->
            Column(Modifier.padding(padding).fillMaxSize()) {
                // On the modules' start screens the update offer as a card (only Android has an updater).
                if (currentFeature != null) updater?.let { UpdateBanner(it, Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when {
                        path == ROUTE_SETTINGS -> SettingsScreen(sections, contexts.size, nav)
                        path == ROUTE_CONTEXTS -> ContextsScreen(features.singleOrNull()?.icon)
                        path == ROUTE_TRASH -> TrashScreen()
                        section != null -> section.Content(nav)
                        else -> routes.screens[path]?.invoke(routeArgs(nav.current), nav) ?: LaunchedEffect(path) { nav.resetTo(features.first().route) }
                    }
                }
            }
        }

      }
        creatingIn?.creator?.invoke(creatingText) { creatingIn = null }
    }

    if (capturing) {
        CaptureDialog(
            targetName = shell.targets.default.displayName,
            contextName = activeContext.name,
            onSave = { text ->
                capturing = false
                shell.capture(text) { scope.launch { snackbar.showSnackbar("${shell.targets.default.displayName} angelegt") } }
            },
            onDismiss = { capturing = false },
        )
    }
}

/** The active context – everything shown and captured refers to it. */
val LocalActiveContext = androidx.compose.runtime.staticCompositionLocalOf<NotesContext> { error("No active context") }

/** Context chip: dot, name, ▾ (40 high, 48 to hit); the menu marks the active context, "Kontexte verwalten …" last. */
@Composable
private fun ContextChip(active: NotesContext, contexts: List<NotesContext>, onSwitch: (String) -> Unit, onManage: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Box(Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClickLabel = "Kontext wechseln") { open = true }
            .semantics { contentDescription = "Kontext: ${active.name}" }, contentAlignment = Alignment.Center) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceVariant) {
                Row(Modifier.height(40.dp).padding(start = 14.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    ColorDot(NoteColors.accent(active.color), size = 10)
                    Spacer(Modifier.width(8.dp))
                    Text(active.name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 200.dp))
                    Icon(Icons.Filled.ArrowDropDown, null)
                }
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (c in contexts) DropdownMenuItem(
                text = { Text(c.name) },
                leadingIcon = { ColorDot(NoteColors.accent(c.color), size = 12) },
                trailingIcon = { if (c.id == active.id) Icon(Icons.Filled.Check, "aktiv") },
                onClick = { open = false; if (c.id != active.id) onSwitch(c.id) },
            )
            HorizontalDivider()
            DropdownMenuItem(text = { Text("Kontexte verwalten …") }, leadingIcon = { Icon(Icons.Outlined.Label, null) }, onClick = { open = false; onManage() })
        }
    }
}

/** First start on a device: pick or create the context to work in (centred, at most 480 wide). */
@Composable
fun ContextPickerScreen(contexts: List<NotesContext>, onPick: (String) -> Unit, onCreate: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    Surface(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()), contentAlignment = Alignment.Center) {
            Column(Modifier.widthIn(max = 480.dp).fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Kontext", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(bottom = 8.dp))
                for (c in contexts) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { onPick(c.id) }, verticalAlignment = Alignment.CenterVertically) {
                        ColorDot(NoteColors.accent(c.color), size = 12)
                        Spacer(Modifier.width(12.dp))
                        Text(c.name, style = MaterialTheme.typography.bodyLarge)
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Neuer Kontext") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Button(onClick = { onCreate(name) }, enabled = name.isNotBlank()) { Text("Anlegen") }
            }
        }
    }
}

/** Settings: one row per area (Kontexte, then the contributed sections), each leading to its page. */
@Composable
private fun SettingsScreen(sections: List<SettingsSection>, contextCount: Int, navigator: Navigator) {
    FormColumn {
        SettingsRow(Icons.Outlined.Label, "Kontexte", "$contextCount", onClick = { navigator.navigate(ROUTE_CONTEXTS) })
        for (s in sections) {
            val status = s.status()
            SettingsRow(
                s.icon, s.title, status?.text,
                onClick = { s.action?.invoke() ?: navigator.navigate(settingsRoute(s.key)) },
                chevron = s.action == null,
                statusColor = if (status?.alert == true) MaterialTheme.colorScheme.error else androidx.compose.ui.graphics.Color.Unspecified,
            )
        }
    }
}

/** Quick capture in the top bar (wide desktop windows): Enter saves, the expand icon opens the editor with the text, Esc clears. */
@Composable
private fun CaptureRow(onCapture: (String) -> Unit, onExpand: (String) -> Unit, modifier: Modifier = Modifier) {
    var text by remember { mutableStateOf("") }
    Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceVariant, modifier = modifier.height(40.dp)) {
        Row(Modifier.padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.foundation.text.BasicTextField(
                value = text,
                onValueChange = { text = it },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.onSurface),
                modifier = Modifier.weight(1f).semantics { contentDescription = "Schnell notieren" }.onPreviewKeyEvent {
                    if (it.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (it.key) {
                        Key.Enter, Key.NumPadEnter -> { if (text.isNotBlank()) onCapture(text.trim()); text = ""; true }
                        Key.Escape -> { if (text.isEmpty()) false else { text = ""; true } }
                        else -> false
                    }
                },
                decorationBox = { inner ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (text.isEmpty()) Text("Schnell notieren …", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        inner()
                    }
                },
            )
            ToolButton(Icons.Outlined.OpenInFull, "Im Editor öffnen", { onExpand(text); text = "" }, size = 40.dp, iconSize = 18.dp)
        }
    }
}
