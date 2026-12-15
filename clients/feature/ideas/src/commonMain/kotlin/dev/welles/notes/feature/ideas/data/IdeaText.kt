package dev.welles.notes.feature.ideas.data

import dev.welles.notes.core.model.ItemLink
import dev.welles.notes.core.model.Markdown

/** Title and preview of an idea's text (as on the web). */
object IdeaText {
    /** First line without markup, a link as its title (as the server shows an idea without title). */
    fun firstLine(content: String): String = ItemLink.titleFrom(content)

    /** The text's lines without markup, without the line an untitled idea takes its title from (or that repeats the title). */
    fun lines(title: String?, content: String): List<String> {
        val lines = Markdown.toPlainText(Markdown.withoutImages(content)).split('\n')
            .map { it.trim().trimStart('•').trim() }.filter { it.isNotEmpty() }
        return if (title == null || lines.firstOrNull()?.let { repeats(title, it) } == true) lines.drop(1) else lines
    }

    /** A line that only repeats the title, case and closing punctuation aside (as on the web). */
    private fun repeats(title: String, line: String): Boolean = bare(title).equals(bare(line), ignoreCase = true)

    private fun bare(s: String): String = s.trim().trimEnd('.', ':', '!', '?', '…').trimEnd()

    /** More than a few words: shown as a card with a longer preview. */
    fun isLong(title: String?, content: String): Boolean = lines(title, content).size > 1 || content.length > 160
}
