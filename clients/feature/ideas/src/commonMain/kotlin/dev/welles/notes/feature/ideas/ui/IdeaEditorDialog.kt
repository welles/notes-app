package dev.welles.notes.feature.ideas.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.automirrored.outlined.CallMerge
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material3.IconButton
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import dev.welles.notes.feature.ideas.IdeasAppIcon
import dev.welles.notes.feature.ideas.data.Idea
import dev.welles.notes.feature.ideas.data.IdeaHint
import dev.welles.notes.feature.ideas.data.IdeaHints
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.outlined.AddTask
import androidx.compose.material.icons.outlined.Forum
import dev.welles.notes.core.ui.serverHas
import dev.welles.notes.core.model.ItemLink
import androidx.compose.material3.AssistChip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.style.TextOverflow
import dev.welles.notes.feature.ideas.data.IdeaLinks
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Air
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.QuestionAnswer
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.welles.notes.core.ui.ImageButton
import dev.welles.notes.core.ui.ImageThumbnails
import dev.welles.notes.core.ui.LinkPreviewRow
import dev.welles.notes.core.ui.LocalAppScope
import dev.welles.notes.core.ui.LocalSnackbar
import dev.welles.notes.core.ui.MarkdownHighlight
import dev.welles.notes.core.ui.MoveToContextDialog
import dev.welles.notes.core.ui.ToolButton
import dev.welles.notes.core.ui.collectAsStateCompat
import dev.welles.notes.core.ui.pasteImages
import dev.welles.notes.core.ui.serverHasAi
import dev.welles.notes.core.ui.rememberImageInsertion
import dev.welles.notes.feature.ideas.data.IdeaRepository
import dev.welles.notes.feature.ideas.data.IdeaStates
import dev.welles.notes.core.model.Ids
import dev.welles.notes.feature.ideas.data.IdeaText
import dev.welles.notes.feature.ideas.data.WriteOutcome
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.koin.compose.viewmodel.koinViewModel

/**
 * One idea over the whole screen: title and text, saved on their own (shortly after typing stops and on leaving).
 * Every save is part of the history, so there is nothing to confirm. [id] null starts a new idea (created once
 * something is written). Changes from elsewhere show right away unless something is typed here. [onOpen]: another
 * idea, from a link (this one is saved as on closing); without it, linked ideas are not shown.
 */
@Composable
fun IdeaEditorDialog(id: String?, onClose: () -> Unit, initialText: String = "", onOpen: ((String) -> Unit)? = null) {
    val vm: IdeaEditorViewModel = koinViewModel()
    val contexts by vm.contextList.collectAsStateCompat()
    val snackbar = LocalSnackbar.current
    // Snackbars outlive the editor (it closes before "Rückgängig" can be tapped).
    val scope = LocalAppScope.current ?: rememberCoroutineScope()
    // The id a new idea gets: fixed before the first save, so an interrupted one cannot create it twice.
    val key = remember { id ?: Ids.newId() }
    // Set once the idea exists.
    var ideaId by remember { mutableStateOf(id) }
    // Where a new idea goes: the context active when the editor opened (a widget may switch it meanwhile).
    var newContext by remember { mutableStateOf<String?>(null) }
    var loaded by remember { mutableStateOf(id == null) }
    var title by remember { mutableStateOf("") }
    // The text as shown: links as [[Titel]], without their id. Each title's link, to store the text with it again.
    val known = remember(id) { mutableMapOf<String, String>() }
    var field by remember { mutableStateOf(TextFieldValue(initialText, TextRange(initialText.length))) }
    val all by vm.all.collectAsStateCompat()
    // The text as stored; a [[Titel]] not picked here (copied, typed, renamed) links to the one idea titled so.
    // The text as stored. A [[Titel]] typed or pasted here (not picked) gets the link of the one idea titled so, once and
    // for good (into known): a list that changes later does not change it again.
    val resolve = { shown: String -> ItemLink.unknown(shown, known).forEach { t -> IdeaLinks.byTitle(all.filter { it.id != key }, t)?.let { known[t] = it } } }
    val text = ItemLink.expand(field.text, known) // not remembered: known changes with remote updates too
    var icon by remember { mutableStateOf<String?>(null) }
    var state by remember { mutableStateOf<String?>(null) }
    var contextId by remember { mutableStateOf<String?>(null) }
    // What is stored: typing is anything that differs from it.
    var saved by remember { mutableStateOf(if (id == null) "" to "" else null) }
    // Deleted, archived or moved: nothing more to save on closing.
    var finished by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf(false) }
    // Claude works on the idea: nothing is typed meanwhile (its answer would replace it).
    var working by remember { mutableStateOf(false) }
    var questions by remember { mutableStateOf<List<String>?>(null) }
    var tasking by remember { mutableStateOf(false) }
    var chatting by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { vm.endChat() } }
    val tasks = serverHas("tasks")
    // What was there before Claude's work ("Rückgängig").
    var before by remember { mutableStateOf("" to "") }
    val ai = serverHasAi()
    val saving = remember { Mutex() }
    val focus = remember { FocusRequester() }
    val current by rememberUpdatedState(title.trim() to text)
    val linking = if (working) null else IdeaLinks.query(field)
    val choices = remember(all, linking, key) { linking?.let { IdeaLinks.search(all, it.second, key) }.orEmpty() }
    val linked = remember(all, text, key) { IdeaLinks.linked(all, key, text) }
    // Hints of the server's care: about another living idea of the same context, not dismissed.
    // Dismissed here, until the sync brings it.
    var hidden by remember { mutableStateOf(emptySet<Pair<String, String?>>()) }
    val hints = remember(all, key, hidden) {
        val me = all.firstOrNull { it.id == key }
        me?.hints.orEmpty().filter { IdeaHints.shown(it.type) && !it.dismissed && (it.type to it.ideaId) !in hidden }.mapNotNull { hint ->
            all.firstOrNull { it.id == hint.ideaId && !it.archived && it.contextId == me?.contextId }?.let { hint to it }
        }
    }

    suspend fun save() = saving.withLock {
        val now = current
        if (finished || !loaded || now == saved) return@withLock
        val context = contextId ?: newContext ?: return@withLock
        if (vm.save(key, context, saved, now.first, now.second, create = id == null)) ideaId = key
        saved = now
    }

    LaunchedEffect(id) {
        if (id != null) {
            val idea = vm.load(id)
            // Gone meanwhile (deleted elsewhere): nothing to edit, and nothing to save over it.
            if (idea == null) {
                finished = true
                onClose()
                return@LaunchedEffect
            }
            title = idea.title ?: ""
            val shown = ItemLink.shorten(idea.content, known)
            field = TextFieldValue(shown, TextRange(shown.length))
            saved = title to idea.content
            icon = idea.icon; state = idea.state; contextId = idea.contextId
        } else newContext = vm.activeContextId()
        loaded = true
        if (id == null || field.text.isEmpty()) runCatching { focus.requestFocus() }
    }

    // Shortly after typing stops.
    LaunchedEffect(current, loaded, newContext) {
        if (!loaded || current == saved) return@LaunchedEffect
        delay(800)
        save()
    }

    // Changes from elsewhere (sync, the server's icon): a field shows them unless it was changed here and not saved yet.
    LaunchedEffect(ideaId) {
        val shown = ideaId ?: return@LaunchedEffect
        vm.observe(shown).collect { idea ->
            if (idea == null) return@collect
            icon = idea.icon; state = idea.state; contextId = idea.contextId
            saving.withLock {
                val remote = (idea.title ?: "") to idea.content
                val base = saved ?: return@withLock
                if (remote == base) return@withLock
                val titleUntouched = current.first == base.first
                val textUntouched = current.second == base.second
                // Only what really changed there (a trailing space being typed or a selection stays).
                if (titleUntouched && remote.first != base.first) title = remote.first
                if (textUntouched && remote.second != base.second) {
                    val shown = ItemLink.shorten(remote.second, known)
                    field = TextFieldValue(shown, TextRange(minOf(field.selection.end, shown.length)))
                }
                saved = (if (titleUntouched) remote.first else base.first) to (if (textUntouched) remote.second else base.second)
            }
        }
    }

    // Leaving in any way saves (in the view model's scope: the dialog is gone by then).
    DisposableEffect(Unit) {
        onDispose {
            val context = contextId ?: newContext
            if (loaded && !finished && current != saved && context != null) vm.saveLater(key, context, saved, current.first, current.second, create = id == null)
        }
    }

    val images = rememberImageInsertion(field, { field = it }) {
        scope.launch { snackbar.showSnackbar("Bild konnte nicht eingefügt werden", duration = SnackbarDuration.Short) }
    }

    fun archive(newState: String) {
        val shown = ideaId ?: return onClose()
        scope.launch {
            save()
            finished = true
            vm.setState(shown, newState)
            onClose()
            snackbar.currentSnackbarData?.dismiss()
            val label = if (newState == IdeaStates.IMPLEMENTED) "Umgesetzt · im Archiv" else "Losgelassen · im Archiv"
            if (snackbar.showSnackbar(label, "Rückgängig", duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed) vm.setState(shown, null)
        }
    }

    /** [undo]: false for a merge (it also lets the other idea go; the history and the archive keep both). */
    suspend fun report(shown: String, outcome: WriteOutcome, done: String, undo: Boolean = true) {
        snackbar.currentSnackbarData?.dismiss()
        if (outcome != WriteOutcome.Done) {
            snackbar.showSnackbar(outcome.message, duration = SnackbarDuration.Short)
            return
        }
        if (!undo) {
            snackbar.showSnackbar(done, duration = SnackbarDuration.Short)
            return
        }
        val after = vm.load(shown)?.let { (it.title ?: "") to it.content }
        if (snackbar.showSnackbar(done, "Rückgängig", duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed && !vm.undo(shown, before, after))
            snackbar.showSnackbar("Inzwischen geändert · die vorige Fassung liegt im Verlauf", duration = SnackbarDuration.Short)
    }

    /** Saves what is typed, then [work] runs with typing stopped; false if it cannot start. */
    fun startWork(work: suspend (String) -> Unit) {
        val shown = ideaId ?: return
        if (working) return
        working = true // at once: a second tap starts nothing
        scope.launch {
            try {
                save()
            } catch (e: Throwable) {
                working = false
                throw e
            }
            before = current
            work(shown)
        }
    }

    fun arrange() = startWork { shown ->
        val outcome = try { vm.arrange(shown) } finally { working = false }
        report(shown, outcome, "Geordnet")
    }

    fun makeTask(name: String) = startWork { shown ->
        val outcome = try { vm.makeTask(shown, name) } finally { working = false }
        snackbar.currentSnackbarData?.dismiss()
        snackbar.showSnackbar(if (outcome == WriteOutcome.Done) "Aufgabe angelegt" else outcome.message, duration = SnackbarDuration.Short)
    }

    fun accept(hint: IdeaHint, other: Idea) {
        when (hint.type) {
            IdeaHints.RELEASE -> archive(IdeaStates.RELEASED)
            IdeaHints.MERGE -> startWork { shown ->
                val outcome = try { vm.merge(shown, other.id) } finally { working = false }
                report(shown, outcome, "Zusammengeführt", undo = false)
            }
            else -> startWork { shown ->
                val outcome = try { vm.link(shown, other.id) } finally { working = false }
                // Done: the line comes with the sync.
                if (outcome != WriteOutcome.Done) {
                    snackbar.currentSnackbarData?.dismiss()
                    snackbar.showSnackbar(outcome.message, duration = SnackbarDuration.Short)
                }
            }
        }
    }

    fun dismiss(hint: IdeaHint, other: Idea) {
        val shown = ideaId ?: return
        val key = hint.type to other.id
        hidden = hidden + key
        scope.launch {
            val outcome = vm.dismiss(shown, hint.type, other.id)
            if (outcome != WriteOutcome.Done) {
                hidden = hidden - key
                snackbar.currentSnackbarData?.dismiss()
                snackbar.showSnackbar(outcome.message, duration = SnackbarDuration.Short)
            }
        }
    }

    fun adopt(messages: List<dev.welles.notes.feature.ideas.data.ChatMessage>) = startWork { shown ->
        val outcome = try { vm.adopt(shown, messages) } finally { working = false }
        report(shown, outcome, "Übernommen")
    }

    fun elaborate() = startWork { shown ->
        val (outcome, asked) = try { vm.questions(shown) } catch (e: Throwable) { working = false; throw e }
        if (outcome != WriteOutcome.Done) {
            working = false
            report(shown, outcome, "")
        } else questions = asked // working until answered or dismissed
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().imePadding().fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    ToolButton(Icons.AutoMirrored.Filled.ArrowBack, "Zurück", onClose)
                    if (icon != null) IdeaSymbol(icon, 28.dp, Modifier.padding(end = 8.dp))
                    val placeholder = IdeaText.firstLine(text).ifEmpty { "Titel" }
                    BasicTextField(
                        value = title,
                        onValueChange = { title = it.replace('\n', ' ').take(500) },
                        readOnly = working,
                        singleLine = true,
                        textStyle = MaterialTheme.typography.titleLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        modifier = Modifier.weight(1f).padding(end = 12.dp),
                        decorationBox = { inner ->
                            Box {
                                if (title.isEmpty()) Text(placeholder, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                                inner()
                            }
                        },
                    )
                }
                IdeaStates.label(state)?.let { label ->
                    Row(Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                        TextButton(onClick = { ideaId?.let { vm.setState(it, null) } }) {
                            Icon(Icons.Outlined.Unarchive, null, Modifier.padding(end = 6.dp))
                            Text("Wieder aufnehmen")
                        }
                    }
                }
                if (working) LinearProgressIndicator(Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 16.dp))
                BasicTextField(
                    value = field,
                    readOnly = working,
                    // The server takes no more (a longer text would stay unsent).
                    onValueChange = {
                        if (it.text != field.text) resolve(it.text)
                        if (ItemLink.expand(it.text, known).length <= IdeaRepository.MAX_CONTENT || it.text.length < field.text.length) field = it
                    },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    visualTransformation = MarkdownHighlight,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.widthIn(max = 720.dp).fillMaxWidth().weight(1f).padding(horizontal = 16.dp, vertical = 8.dp)
                        .verticalScroll(rememberScrollState()).focusRequester(focus).pasteImages(images.paste),
                    decorationBox = { inner ->
                        Box {
                            if (field.text.isEmpty()) Text("Idee …", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            inner()
                        }
                    },
                )
                ImageThumbnails(field.text, onClick = { image -> field = field.copy(selection = TextRange(image.end)); runCatching { focus.requestFocus() } },
                    modifier = Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 16.dp))
                LinkPreviewRow(field.text, Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
                val chips = if (choices.isNotEmpty()) choices else if (onOpen != null) linked else emptyList()
                if (chips.isNotEmpty()) LazyRow(
                    Modifier.widthIn(max = 720.dp).fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(chips, key = { it.id }) { other ->
                        AssistChip(
                            onClick = {
                                val at = linking
                                if (choices.isNotEmpty() && at != null) {
                                    // The server takes no more (a longer text would stay unsent).
                                    IdeaLinks.insert(field, at.first, other, known).takeIf { ItemLink.expand(it.text, known).length <= IdeaRepository.MAX_CONTENT }?.let { field = it }
                                }
                                else onOpen?.invoke(other.id)
                            },
                            label = { Text(other.displayTitle, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            leadingIcon = {
                                if (other.icon != null) IdeaSymbol(other.icon, 18.dp)
                                else Icon(IdeasAppIcon, null, Modifier.size(18.dp), tint = Color.Unspecified)
                            },
                            modifier = Modifier.widthIn(max = 240.dp).alpha(if (other.archived && choices.isEmpty()) .6f else 1f),
                        )
                    }
                }
                if (ideaId != null && !IdeaStates.archived(state)) hints.forEach { (hint, other) ->
                    HintRow(hint, other, enabled = !working && (hint.type != IdeaHints.MERGE || ai), dismissable = !working,
                        onOpen = onOpen?.let { open -> { open(other.id) } },
                        onAccept = { accept(hint, other) },
                        onDismiss = { dismiss(hint, other) })
                }
                Row(Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (!working) ImageButton(images.picker)
                    if (ideaId != null) ToolButton(Icons.Outlined.History, "Verlauf", { scope.launch { save(); history = true } })
                    if (ideaId != null && ai) {
                        ToolButton(Icons.Outlined.AutoFixHigh, "Ordnen", ::arrange, enabled = !working && field.text.isNotBlank())
                        ToolButton(Icons.Outlined.QuestionAnswer, "Ausarbeiten", ::elaborate, enabled = !working && (field.text.isNotBlank() || title.isNotBlank()))
                        ToolButton(Icons.Outlined.Forum, "Gespräch", { scope.launch { save(); chatting = true } })
                    }
                    Spacer(Modifier.weight(1f))
                    if (ideaId != null && !IdeaStates.archived(state)) {
                        TextButton(onClick = { archive(IdeaStates.IMPLEMENTED) }) {
                            Icon(Icons.Outlined.TaskAlt, null, Modifier.padding(end = 6.dp)); Text("Umgesetzt")
                        }
                        TextButton(onClick = { archive(IdeaStates.RELEASED) }) {
                            Icon(Icons.Outlined.Air, null, Modifier.padding(end = 6.dp)); Text("Loslassen")
                        }
                    }
                    if (ideaId != null) Box {
                        ToolButton(Icons.Filled.MoreVert, "Mehr", { menu = true })
                        DropdownMenu(menu, { menu = false }) {
                            if (tasks) DropdownMenuItem(
                                text = { Text("Daraus Aufgabe machen …") }, leadingIcon = { Icon(Icons.Outlined.AddTask, null) },
                                enabled = !working,
                                onClick = { menu = false; tasking = true },
                            )
                            if (contexts.size > 1) DropdownMenuItem(
                                text = { Text("In Kontext verschieben …") }, leadingIcon = { Icon(Icons.AutoMirrored.Outlined.DriveFileMove, null) },
                                onClick = { menu = false; moving = true },
                            )
                            DropdownMenuItem(
                                text = { Text("Löschen") }, leadingIcon = { Icon(Icons.Outlined.Delete, null) },
                                onClick = {
                                    menu = false
                                    val shown = ideaId ?: return@DropdownMenuItem
                                    scope.launch {
                                        save()
                                        finished = true
                                        vm.delete(shown)
                                        onClose()
                                        snackbar.currentSnackbarData?.dismiss()
                                        if (snackbar.showSnackbar("Idee gelöscht", "Rückgängig", duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed) vm.restore(shown)
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    val shown = ideaId
    if (moving && shown != null) {
        MoveToContextDialog(contexts, exclude = contextId, onPick = { target ->
            val from = contextId
            moving = false
            scope.launch {
                save()
                finished = true
                vm.moveTo(shown, target)
                onClose()
                snackbar.currentSnackbarData?.dismiss()
                val r = snackbar.showSnackbar("Idee verschoben", "Rückgängig", duration = SnackbarDuration.Short)
                if (r == SnackbarResult.ActionPerformed && from != null) vm.moveTo(shown, from)
            }
        }, onDismiss = { moving = false })
    }

    questions?.let { asked ->
        if (shown == null) return@let
        IdeaQuestionsDialog(
            asked,
            onAnswer = { answers ->
                questions = null
                scope.launch {
                    val outcome = try { vm.answer(shown, answers) } finally { working = false }
                    report(shown, outcome, "Eingearbeitet")
                }
            },
            onDismiss = { questions = null; working = false },
        )
    }

    if (chatting && shown != null) IdeaChatDialog(
        vm.chat(shown), busy = working,
        onAdopt = {
            val messages = vm.chat(shown).conversation()
            chatting = false
            adopt(messages)
        },
        onClose = { chatting = false; vm.endChat() }, // closing drops the conversation, as on the web
    )

    if (tasking && shown != null) IdeaTaskDialog(
        initial = title.trim().ifEmpty { ItemLink.titleFrom(text) },
        onCreate = { name -> tasking = false; makeTask(name) },
        onDismiss = { tasking = false },
    )

    if (history && shown != null) IdeaHistoryDialog(
        shown, vm,
        onRestored = { history = false; scope.launch { snackbar.showSnackbar("Fassung wiederhergestellt", duration = SnackbarDuration.Short) } },
        onFailed = { scope.launch { snackbar.showSnackbar("Verlauf nur online", duration = SnackbarDuration.Short) } },
        onClose = { history = false },
    )
}

/** One hint of the server's care: what it says about which idea, and why; its action and "Ausblenden". */
@Composable
private fun HintRow(hint: IdeaHint, other: Idea, enabled: Boolean, dismissable: Boolean, onOpen: (() -> Unit)?, onAccept: () -> Unit, onDismiss: () -> Unit) {
    val (icon, label, action) = when (hint.type) {
        IdeaHints.MERGE -> Triple(Icons.AutoMirrored.Outlined.CallMerge, "Dieselbe Idee wie", "Zusammenführen")
        IdeaHints.RELEASE -> Triple(Icons.Outlined.Air, "Überholt von", "Loslassen")
        else -> Triple(Icons.Outlined.Link, "Gehört zu", "Verknüpfen")
    }
    Row(
        Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp)
            .clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f).padding(horizontal = 10.dp, vertical = 6.dp).let { if (onOpen != null) it.clickable(onClick = onOpen) else it }) {
            Text(
                buildAnnotatedString {
                    append("$label ")
                    withStyle(SpanStyle(fontWeight = FontWeight.Medium)) { append(other.displayTitle) }
                },
                style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            hint.reason?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        TextButton(onClick = onAccept, enabled = enabled) { Text(action) }
        IconButton(onClick = onDismiss, enabled = dismissable) { Icon(Icons.Outlined.Close, "Ausblenden") }
    }
}
