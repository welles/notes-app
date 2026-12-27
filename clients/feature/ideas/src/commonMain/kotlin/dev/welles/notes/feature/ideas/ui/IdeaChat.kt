package dev.welles.notes.feature.ideas.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.PostAdd
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.welles.notes.core.ui.LinkPreviews
import dev.welles.notes.core.ui.MarkdownStyles
import dev.welles.notes.core.ui.ToolButton
import dev.welles.notes.core.ui.markdownAnnotated
import dev.welles.notes.feature.ideas.data.ChatEnd
import dev.welles.notes.feature.ideas.data.ChatEvent
import dev.welles.notes.feature.ideas.data.ChatMessage
import dev.welles.notes.feature.ideas.data.IdeaWriting
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** One message: the person's, or Claude's as it arrives. */
class ChatTurn(val fromUser: Boolean, text: String) {
    var text by mutableStateOf(text)
    var searching by mutableStateOf<String?>(null)
    var streaming by mutableStateOf(false)
    var note by mutableStateOf<String?>(null)
    val sources = mutableStateListOf<Pair<String, String>>()
}

/**
 * The conversation about one idea, kept only while the idea is open (never stored). Answers stream in [scope] (the
 * ViewModel's): turning the phone keeps it.
 */
class IdeaChat(
    val ideaId: String,
    private val writing: IdeaWriting,
    private val scope: CoroutineScope,
    /** Before each question: brings the idea to the server (Claude reads it there); a reason not to ask, if any. */
    private val prepare: suspend () -> ChatEnd? = { null },
) {
    val turns = mutableStateListOf<ChatTurn>()
    var input by mutableStateOf("")
    /** An answer is coming (state, so the send button comes back when the job ends). */
    var streaming by mutableStateOf(false)
        private set
    private var job: Job? = null

    /** Answers that brought something; the person can have them written into the idea. */
    val adoptable: Boolean get() = !streaming && turns.any { !it.fromUser && it.text.isNotBlank() }

    val full: Boolean get() = turns.count { it.fromUser || it.text.isNotEmpty() } >= MAX_MESSAGES - 1

    /** The conversation as Claude reads it: answers that brought nothing left out, sources with their answer. */
    fun conversation(): List<ChatMessage> = turns.filter { it.fromUser || it.text.isNotBlank() }.map { turn ->
        val sources = if (turn.fromUser || turn.sources.isEmpty()) ""
        else "\n\nQuellen:\n" + turn.sources.joinToString("\n") { (url, title) -> "- [${title.replace('[', '(').replace(']', ')')}](${url.replace(" ", "%20").replace("(", "%28").replace(")", "%29")})" }
        ChatMessage(turn.fromUser, turn.text.trimEnd() + sources)
    }

    fun send() {
        val text = input.trim()
        if (text.isEmpty() || streaming || full) return
        turns.removeAll { !it.fromUser && it.text.isEmpty() } // notes of failed attempts
        val question = ChatTurn(true, text)
        turns.add(question)
        input = ""
        val messages = conversation()
        val answer = ChatTurn(false, "").apply { streaming = true }
        turns.add(answer)
        stopping = false
        streaming = true
        job = scope.launch {
            var end: ChatEnd? = null
            try {
                end = try {
                    prepare()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    ChatEnd.Offline
                }
                if (end == null) writing.chat(ideaId, messages).collect { event ->
                    when (event) {
                        is ChatEvent.Text -> { answer.text += event.delta; answer.searching = null }
                        is ChatEvent.Searching -> answer.searching = event.query ?: ""
                        is ChatEvent.Source -> if (answer.sources.none { it.first == event.url }) answer.sources.add(event.url to event.title)
                        is ChatEvent.End -> if (end == null) end = event.reason
                    }
                }
            } finally {
                streaming = false
                answer.streaming = false
                answer.searching = null
                if (answer.text.isBlank() || end == ChatEnd.Refused) {
                    // Nothing came, or a refusal (a fragment of it would go along with every later message): the
                    // message goes back into the field.
                    turns.remove(answer)
                    turns.remove(question)
                    if (input.isEmpty()) input = question.text
                    val reason = if (stopping) "Angehalten"
                    else end?.takeIf { it != ChatEnd.Cut }?.message ?: ChatEnd.Failed.message
                    turns.add(ChatTurn(false, "").apply { note = reason })
                } else if (end != null && end != ChatEnd.Done && answer.note == null && !stopping) {
                    answer.note = if (end == ChatEnd.Cut) end!!.message else "Antwort unvollständig"
                }
            }
        }
    }

    private var stopping = false

    fun stop() {
        val running = job ?: return
        stopping = true
        turns.lastOrNull { !it.fromUser }?.let { if (it.streaming && it.text.isNotBlank()) it.note = "Angehalten" }
        running.cancel()
    }

    fun close() {
        job?.cancel()
    }

    companion object {
        const val MAX_MESSAGES = 40
        /** The person's messages (Claude's may be longer). */
        const val MAX_LENGTH = 10_000
    }
}

/** The conversation, full screen over the idea. */
@Composable
internal fun IdeaChatDialog(chat: IdeaChat, busy: Boolean, onAdopt: () -> Unit, onClose: () -> Unit) {
    val list = rememberLazyListState()
    val last = chat.turns.lastOrNull()
    LaunchedEffect(chat.turns.size, last?.text?.length, last?.sources?.size) {
        if (chat.turns.isNotEmpty()) list.animateScrollToItem(chat.turns.lastIndex, Int.MAX_VALUE / 2)
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().imePadding().fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    ToolButton(Icons.AutoMirrored.Filled.ArrowBack, "Zurück", onClose)
                    Text("Gespräch", style = MaterialTheme.typography.titleLarge)
                }
                LazyColumn(
                    Modifier.weight(1f).widthIn(max = 720.dp).fillMaxWidth(),
                    state = list,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    items(chat.turns) { turn -> if (turn.fromUser) UserMessage(turn.text) else ClaudeMessage(turn) }
                }
                Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (chat.adoptable) OutlinedButton(onClick = onAdopt, enabled = !busy) {
                        Icon(Icons.Outlined.PostAdd, null, Modifier.padding(end = 8.dp)); Text("Ins Dokument übernehmen")
                    }
                    Row(verticalAlignment = Alignment.Bottom) {
                        OutlinedTextField(
                            value = chat.input,
                            onValueChange = { chat.input = it.take(IdeaChat.MAX_LENGTH) },
                            placeholder = { Text("Nachricht an Claude") },
                            maxLines = 6,
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                            modifier = Modifier.weight(1f),
                        )
                        if (chat.streaming) ToolButton(Icons.Filled.Stop, "Anhalten", chat::stop)
                        else ToolButton(Icons.AutoMirrored.Filled.Send, "Senden", chat::send, enabled = chat.input.isNotBlank() && !chat.full)
                    }
                }
            }
        }
    }
}

@Composable
private fun UserMessage(text: String) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(16.dp, 16.dp, 4.dp, 16.dp), modifier = Modifier.widthIn(max = 560.dp)) {
            Text(text, Modifier.padding(horizontal = 14.dp, vertical = 10.dp), style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
private fun ClaudeMessage(turn: ChatTurn) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val ink = MaterialTheme.colorScheme.onSurface
    val styles = remember(ink) { MarkdownStyles(ink) }
    val uri = LocalUriHandler.current
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (turn.text.isNotEmpty()) Text(markdownAnnotated(turn.text, styles), style = MaterialTheme.typography.bodyLarge)
        // Only pages the web search found: an address Claude wrote itself could carry the idea's text to its site.
        if (!turn.streaming && turn.sources.isNotEmpty()) LinkPreviews(turn.text, only = turn.sources.map { it.first }.toSet())
        val searching = turn.searching
        if (turn.streaming && searching != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(Icons.Outlined.TravelExplore, null, Modifier.size(18.dp), tint = muted)
            Text(if (searching.isNotEmpty()) "Sucht „$searching“ …" else "Sucht im Web …", color = muted, style = MaterialTheme.typography.bodyMedium)
        } else if (turn.streaming && turn.text.isEmpty()) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        if (turn.sources.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            turn.sources.forEach { (url, title) ->
                Text(
                    title, color = muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 240.dp).padding(vertical = 4.dp)
                        .clickable { runCatching { uri.openUri(url) } },
                )
            }
        }
        turn.note?.let { Text(it, color = muted, style = MaterialTheme.typography.bodyMedium) }
    }
}
