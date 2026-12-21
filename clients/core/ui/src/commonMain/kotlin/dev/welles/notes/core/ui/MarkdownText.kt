package dev.welles.notes.core.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.em
import dev.welles.notes.core.model.ItemLink
import dev.welles.notes.core.model.Markdown

/**
 * Styles of the basic Markdown of notes (see [Markdown]), relative to the surrounding text whose colour is [ink]
 * (faded parts are made from it, so they show on paper and on dark surfaces alike).
 */
class MarkdownStyles(ink: Color, codeBackground: Color = ink.copy(alpha = .1f), syntaxAlpha: Float = .45f) {
    fun heading(level: Int) = SpanStyle(
        fontWeight = FontWeight.Bold,
        fontSize = when (level) { 1 -> 1.25.em; 2 -> 1.1.em; else -> 1.em },
    )
    val strong = SpanStyle(fontWeight = FontWeight.Bold)
    val emphasis = SpanStyle(fontStyle = FontStyle.Italic)
    val strike = SpanStyle(textDecoration = TextDecoration.LineThrough)
    val code = SpanStyle(fontFamily = monospaceFamily, background = codeBackground, fontSize = .92.em)
    val link = SpanStyle(textDecoration = TextDecoration.Underline)
    val done = SpanStyle(textDecoration = TextDecoration.LineThrough, color = ink.copy(alpha = .6f))
    val marker = SpanStyle(color = ink.copy(alpha = .7f))

    /** Markup characters in the editor: still visible, but faded. */
    val syntax = SpanStyle(color = ink.copy(alpha = syntaxAlpha))

    fun of(style: Markdown.Style) = when (style) {
        Markdown.Style.Strong -> strong
        Markdown.Style.Emphasis -> emphasis
        Markdown.Style.Strike -> strike
    }

    companion object {
        /** On sticky paper. */
        val Paper = MarkdownStyles(NoteColors.text, Color.Black.copy(alpha = .07f), syntaxAlpha = .4f)
    }
}

/**
 * Rendered Markdown (markup removed, links clickable) for display, e.g. on sticky cards. Links to items open through
 * [onItem]; without it they are only styled (no app to open them).
 */
fun markdownAnnotated(text: String, styles: MarkdownStyles = MarkdownStyles.Paper, onItem: ((ItemLink) -> Unit)? = null): AnnotatedString = buildAnnotatedString {
    Markdown.parse(text).forEachIndexed { i, block ->
        if (i > 0) append('\n')
        when (block) {
            is Markdown.Heading -> withStyle(styles.heading(block.level)) { inlines(block.inlines, styles, onItem) }
            is Markdown.ListItem -> {
                append("    ".repeat(block.indent))
                withStyle(styles.marker) {
                    append(when (block.checked) { null -> block.marker; true -> "☑"; false -> "☐" })
                }
                append(' ')
                if (block.checked == true) withStyle(styles.done) { inlines(block.inlines, styles, onItem) } else inlines(block.inlines, styles, onItem)
            }
            is Markdown.Rule -> withStyle(styles.syntax) { append("────────────") }
            is Markdown.Line -> inlines(block.inlines, styles, onItem)
        }
    }
}

private fun AnnotatedString.Builder.inlines(nodes: List<Markdown.Inline>, styles: MarkdownStyles, onItem: ((ItemLink) -> Unit)?) {
    for (n in nodes) when (n) {
        is Markdown.Text -> append(n.text)
        is Markdown.Code -> withStyle(styles.code) { append(n.text) }
        is Markdown.Styled -> withStyle(styles.of(n.style)) { inlines(n.children, styles, onItem) }
        is Markdown.Link -> when (val item = ItemLink.parse(n.url)) {
            null -> withLink(LinkAnnotation.Url(n.url, TextLinkStyles(styles.link))) { inlines(n.children, styles, onItem) }
            else -> if (onItem == null) withStyle(styles.link) { inlines(n.children, styles, null) }
            else withLink(LinkAnnotation.Clickable(item.toString(), TextLinkStyles(styles.link)) { onItem(item) }) { inlines(n.children, styles, onItem) }
        }
        is Markdown.Image -> withStyle(styles.syntax) { append(n.alt.ifEmpty { "[Bild]" }) }
    }
}

/**
 * For each position of [markdownAnnotated]`(text)` (0..length), the position in [text] it shows, e.g. to put the
 * cursor of an editor where the rendered text was clicked. Exact inside text and code; markup that is drawn
 * differently (list markers, rules, images) maps to the start of its content. Must follow [markdownAnnotated] exactly.
 */
fun markdownSourceOffsets(text: String): IntArray {
    val map = ArrayList<Int>(text.length + 1)
    fun at(source: Int, count: Int, contiguous: Boolean) = repeat(count) { map += if (contiguous) source + it else source }
    fun inlines(nodes: List<Markdown.Inline>) {
        for (n in nodes) when (n) {
            is Markdown.Text -> if (n.text.length == n.end - n.start) at(n.start, n.text.length, contiguous = true) else {
                // With `\`-escapes: the text is the source without the backslashes, so each character is the next equal one.
                var p = n.start
                for (c in n.text) {
                    while (p < n.end - 1 && text[p] != c) p++
                    map += p
                    if (p < n.end - 1) p++
                }
            }
            is Markdown.Code -> at(n.start + 1, n.text.length, contiguous = true)
            is Markdown.Styled -> inlines(n.children)
            is Markdown.Link -> inlines(n.children)
            is Markdown.Image -> at(n.start, n.alt.ifEmpty { "[Bild]" }.length, contiguous = false)
        }
    }
    var end = 0
    Markdown.parse(text).forEachIndexed { i, block ->
        // The line break after a line: its end.
        if (i > 0) at(end, 1, contiguous = false)
        when (block) {
            is Markdown.Heading -> inlines(block.inlines)
            is Markdown.ListItem -> {
                val marker = when (block.checked) { null -> block.marker; else -> "☐" }
                at(block.contentStart, 4 * block.indent + marker.length + 1, contiguous = false)
                inlines(block.inlines)
            }
            is Markdown.Rule -> at(block.start, "────────────".length, contiguous = false)
            is Markdown.Line -> inlines(block.inlines)
        }
        end = block.end
    }
    map += end
    return map.toIntArray()
}

/** [MarkdownHighlighter] on sticky paper. */
val MarkdownHighlight = MarkdownHighlighter(NoteColors.text)

/**
 * Styles Markdown in place while typing: the text stays exactly as typed (identity offsets),
 * headings get bigger, emphasis is applied and markup characters are faded (from [ink], the text's colour).
 */
data class MarkdownHighlighter(val ink: Color) : VisualTransformation {
    private val styles = MarkdownStyles(ink)

    override fun filter(text: AnnotatedString): TransformedText =
        TransformedText(highlight(text.text), OffsetMapping.Identity)

    fun highlight(source: String): AnnotatedString = buildAnnotatedString {
        append(source)
        for (block in Markdown.parse(source)) when (block) {
            is Markdown.Heading -> {
                addStyle(styles.heading(block.level), block.start, block.end)
                addStyle(styles.syntax, block.start, block.contentStart)
                inlines(block.inlines)
            }
            is Markdown.ListItem -> {
                addStyle(styles.marker, block.start, block.contentStart)
                if (block.checked == true) addStyle(styles.done, block.contentStart, block.end)
                inlines(block.inlines)
            }
            is Markdown.Rule -> addStyle(styles.syntax, block.start, block.end)
            is Markdown.Line -> inlines(block.inlines)
        }
        // A link as an editor shows it, without its id: [[Titel]] (ItemLink.shorten).
        for (m in shortLink.findAll(source)) {
            addStyle(styles.syntax, m.range.first, m.range.first + 2)
            addStyle(styles.link, m.range.first + 2, m.range.last - 1)
            addStyle(styles.syntax, m.range.last - 1, m.range.last + 1)
        }
    }

    private companion object {
        val shortLink = Regex("\\[\\[([^\\[\\]\\n]+)\\]\\]")
    }

    private fun AnnotatedString.Builder.inlines(nodes: List<Markdown.Inline>) {
        for (n in nodes) when (n) {
            is Markdown.Text -> Unit
            is Markdown.Code -> {
                addStyle(styles.code, n.start, n.end)
                addStyle(styles.syntax, n.start, n.start + 1)
                addStyle(styles.syntax, n.end - 1, n.end)
            }
            is Markdown.Styled -> {
                addStyle(styles.of(n.style), n.contentStart, n.contentEnd)
                addStyle(styles.syntax, n.start, n.contentStart)
                addStyle(styles.syntax, n.contentEnd, n.end)
                inlines(n.children)
            }
            is Markdown.Link -> {
                addStyle(styles.link, n.contentStart, n.contentEnd)
                if (n.contentStart != n.start) {
                    addStyle(styles.syntax, n.start, n.contentStart)
                    addStyle(styles.syntax, n.contentEnd, n.end)
                }
                inlines(n.children)
            }
            is Markdown.Image -> addStyle(styles.syntax, n.start, n.end)
        }
    }
}
