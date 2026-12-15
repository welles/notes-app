package dev.welles.notes.feature.ideas.data

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import dev.welles.notes.core.model.ItemLink

/** Links between ideas: "[[" to pick one, and the ideas linked with one (as on the server, `IdeasService`). */
object IdeaLinks {
    private val typed = Regex("\\[\\[([^\\[\\]\\n]{0,60})$")

    /** "[[…" right before the caret (not inside a `[[Titel]]` already there): where it starts and what is typed after it. */
    fun query(field: TextFieldValue): Pair<Int, String>? {
        if (!field.selection.collapsed || ItemLink.inShortLink(field.text, field.selection.start)) return null
        val m = typed.find(field.text.substring(0, field.selection.start)) ?: return null
        return m.range.first to m.groupValues[1]
    }

    /** Ideas to link to: title or first line contains [query], living ones first, last touched first; not [except]. */
    fun search(all: List<Idea>, query: String, except: String, max: Int = 8): List<Idea> {
        val q = query.trim().lowercase()
        return all.filter { it.id != except && (q.isEmpty() || it.displayTitle.lowercase().contains(q)) }
            .sortedWith(compareBy<Idea> { it.archived }.thenByDescending { it.touchedAt })
            .take(max)
    }

    /**
     * [field] (as the editor shows it) with "[[…" before the caret (starting at [start]) replaced by a link to [idea]: as
     * `[[Titel]]`, its link added to [known] (see `ItemLink.toEditor`).
     */
    fun insert(field: TextFieldValue, start: Int, idea: Idea, known: MutableMap<String, String>): TextFieldValue {
        val link = ItemLink(ItemLink.IDEA, idea.id).toEditor(idea.title ?: ItemLink.titleFrom(idea.content), known)
        val end = field.selection.start
        return TextFieldValue(field.text.substring(0, start) + link + field.text.substring(end), TextRange(start + link.length))
    }

    /** The link of the one idea titled [title] (case aside), if there is exactly one: for a `[[Titel]]` not picked here. */
    fun byTitle(all: List<Idea>, title: String): String? =
        all.filter { it.displayTitle.equals(title, ignoreCase = true) }.singleOrNull()?.let { ItemLink(ItemLink.IDEA, it.id).toString() }

    /** Ideas [content] (of idea [id]) links to, in order, then those whose text links to it, last touched first. */
    fun linked(all: List<Idea>, id: String, content: String): List<Idea> {
        val byId = all.associateBy { it.id }
        val to = ItemLink.inText(content).filter { it.kind == ItemLink.IDEA && it.id != id }.map { it.id }
        val me = ItemLink(ItemLink.IDEA, id)
        val key = me.toString()
        val incoming = all.filter { it.id != id && it.id !in to && key in it.content && me in ItemLink.inText(it.content) }
            .sortedByDescending { it.touchedAt }
        return to.mapNotNull { byId[it] } + incoming
    }
}
