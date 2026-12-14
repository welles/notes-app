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

    companion object {
        const val IDEA = "idea"
        private val kinds = setOf(IDEA)
        private val rx = Regex("^([a-z]+):([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})$")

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
