package dev.welles.notes.core.model

/**
 * A link from one item to another as Markdown refers to it: `[Titel](idea:<id>)` – the same as the server's
 * `Notes.Core/Web/ItemLink.cs`. The id is a lowercase UUID with hyphens. Modules do not know each other: the core knows
 * the kinds.
 */
data class ItemLink(val kind: String, val id: String) {
    override fun toString(): String = "$kind:$id"

    /** The Markdown of a link, e.g. `[Podcast](idea:…)`; brackets in the title are dropped. */
    fun toMarkdown(title: String): String =
        "[${title.replace("[", "").replace("]", "").replace('\n', ' ').trim().ifEmpty { "…" }}]($this)"

    /**
     * What an editor inserts for a link to this item titled [title]: the short form `[[Titel]]`, known from now on, or
     * the whole link if the title already stands for another one (as the server's `ItemLink.ToEditor`).
     */
    fun toEditor(title: String, known: MutableMap<String, String>): String {
        val markdown = toMarkdown(title)
        val shortTitle = markdown.substring(1, markdown.indexOf("]("))
        if (known[shortTitle]?.let { it != toString() } == true) return markdown
        known[shortTitle] = toString()
        return "[[$shortTitle]]"
    }

    companion object {
        const val IDEA = "idea"
        const val TASK = "task"

        /** What a title written as `[[Titel]]` in the stored text stands for in an editor's map: text, no link. */
        const val TEXT = ""
        private val kinds = setOf(IDEA, TASK)
        private val rx = Regex("^([a-z]+):([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})$")

        /** A title for a link from free text (an item without title): its first line without markup, at most 80 characters (as the server). */
        fun titleFrom(text: String?): String {
            val line = (text ?: "").split('\n').map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: ""
            val plain = Markdown.toPlainText(line).trimStart('•', '☐', '☑', ' ').trim()
            return if (plain.length <= 80) plain else plain.take(79).trimEnd() + "…"
        }

        private val linkRx = Regex("(?<!!)\\[([^\\[\\]\\n]+)\\]\\(([a-z]+:[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\\)")
        private val shortRx = Regex("\\[\\[([^\\[\\]\\n]+)\\]\\]")

        /**
         * The text as an editor shows it: each item link as `[[Titel]]`, without its id (as the server's
         * `ItemLink.Shorten`). [known] gets each title's link, for [expand]. A link stays whole where its short form would
         * not come back as itself: a title already standing for another link, or written as `[[Titel]]` already.
         */
        fun shorten(markdown: String, known: MutableMap<String, String>): String {
            // [[Titel]] already in the text is text: known as such (empty), it never becomes a link.
            val literal = if ("[[" in markdown) shortRx.findAll(markdown).map { it.groupValues[1] }.toSet() else emptySet()
            literal.forEach { known[it] = TEXT }
            if ("](" !in markdown) return markdown
            return linkRx.replace(markdown) { m ->
                val (title, url) = m.groupValues[1] to m.groupValues[2]
                when {
                    parse(url) == null || title in literal -> m.value
                    known[title]?.let { it != url } == true -> m.value
                    else -> { known[title] = url; "[[$title]]" }
                }
            }
        }

        /**
         * The editor's text back as stored: `[[Titel]]` of a [known] title as its link, else the link [resolve] finds for
         * it (e.g. the one idea of that title: copied from another idea, or typed); any other stays as typed.
         */
        fun expand(text: String, known: Map<String, String>, resolve: (String) -> String? = { null }): String =
            if ("[[" !in text) text
            else shortRx.replace(text) { m ->
                (known[m.groupValues[1]] ?: resolve(m.groupValues[1]))?.takeIf { it.isNotEmpty() }?.let { "[${m.groupValues[1]}]($it)" } ?: m.value
            }

        /** Titles written as `[[Titel]]` that [known] has nothing for (neither a link nor text). */
        fun unknown(text: String, known: Map<String, String>): List<String> =
            if ("[[" !in text) emptyList() else shortRx.findAll(text).map { it.groupValues[1] }.filter { it !in known }.distinct().toList()

        /** Whether the caret at [at] is inside a `[[Titel]]` already closed (no search for a new link there). */
        fun inShortLink(text: String, at: Int): Boolean =
            shortRx.findAll(text).any { at > it.range.first + 1 && at < it.range.last }

        fun parse(url: String): ItemLink? =
            rx.matchEntire(url)?.takeIf { it.groupValues[1] in kinds }?.let { ItemLink(it.groupValues[1], it.groupValues[2]) }

        /** All item links of a Markdown text, in order (each once). */
        fun inText(markdown: String): List<ItemLink> {
            if ("](" !in markdown) return emptyList()
            val found = LinkedHashSet<ItemLink>()
            fun collect(nodes: List<Markdown.Inline>) {
                for (n in nodes) when (n) {
                    is Markdown.Link -> parse(n.url)?.let(found::add)
                    is Markdown.Styled -> collect(n.children)
                    else -> Unit
                }
            }
            for (b in Markdown.parse(markdown)) when (b) {
                is Markdown.Heading -> collect(b.inlines)
                is Markdown.ListItem -> collect(b.inlines)
                is Markdown.Line -> collect(b.inlines)
                is Markdown.Rule -> Unit
            }
            return found.toList()
        }
    }
}
