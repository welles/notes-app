package dev.welles.notes.feature.ideas.data

import dev.welles.notes.core.data.Trash
import dev.welles.notes.core.model.Markdown

/** Title and preview of an idea's text (as on the web). */
object IdeaText {
    /** First line without markup (as the server shows an idea without title). */
    fun firstLine(content: String): String = Trash.firstLine(content)

    /** The text's lines without markup, without the line an untitled idea takes its title from. */
    fun lines(title: String?, content: String): List<String> {
        val lines = Markdown.toPlainText(Markdown.withoutImages(content)).split('\n')
            .map { it.trim().trimStart('•').trim() }.filter { it.isNotEmpty() }
        return if (title == null) lines.drop(1) else lines
    }

    /** More than a few words: shown as a card with a longer preview. */
    fun isLong(title: String?, content: String): Boolean = lines(title, content).size > 1 || content.length > 160
}
