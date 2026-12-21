package dev.welles.notes.core.ui

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

class ImagesTest {
    private val a = "image:" + "a".repeat(64) + ".webp"
    private val b = "https://example.org/b.png"

    @Test
    fun text_pieces_know_where_they_start() {
        val samples = listOf(
            "Foto\n![Foto]($b)\nFoto",
            "x\n![]($b)\na",
            "# Titel\n![Foto]($a)\nund weiter ![]($b) Ende",
            "- eins\n- ![]($a)\n  danach",
            "  vorne ![]($b)",
        )
        for (s in samples) {
            val parts = markdownPartsAt(s)
            assertEquals(markdownParts(s), parts.map { it.second }, s)
            for ((start, part) in parts) if (part is MarkdownPart.Text) {
                assertEquals(part.source, s.substring(start, start + part.source.length), s)
            }
        }
        // The last "Foto" is the line after the image, not the alt text.
        val foto = "Foto\n![Foto]($b)\nFoto"
        assertEquals(foto.lastIndexOf("Foto"), markdownPartsAt(foto).last().first)
    }

    @Test
    fun text_is_cut_at_its_images() {
        assertEquals(
            listOf(MarkdownPart.Text("# Titel"), MarkdownPart.Image(a, "Foto"), MarkdownPart.Text("und weiter"), MarkdownPart.Image(b, "")),
            markdownParts("# Titel\n![Foto]($a)\nund weiter ![]($b)"),
        )
    }

    @Test
    fun pieces_with_nothing_to_show_are_left_out() {
        assertEquals(listOf(MarkdownPart.Image(a, ""), MarkdownPart.Image(b, "")), markdownParts("- ![]($a)\n\n- [ ] ![]($b)\n"))
        assertEquals(emptyList(), markdownParts("  \n"))
        assertEquals(listOf(MarkdownPart.Text("`![]($a)`")), markdownParts("`![]($a)`"))
    }

    @Test
    fun inserted_images_stand_on_their_own_lines() {
        assertEquals(TextFieldValue("ab\n![](x)\ncd", TextRange(10)), TextFieldValue("abcd", TextRange(2)).withBlock("![](x)"))
        assertEquals(TextFieldValue("![](x)\nab", TextRange(7)), TextFieldValue("ab", TextRange(0)).withBlock("![](x)"))
        assertEquals(TextFieldValue("a\n![](x)\nd", TextRange(8)), TextFieldValue("a\nbc\nd", TextRange(2, 4)).withBlock("![](x)"))
    }

    private fun png(width: Int, height: Int): ByteArray = ByteArrayOutputStream().also {
        ImageIO.write(BufferedImage(width, height, BufferedImage.TYPE_INT_RGB), "png", it)
    }.toByteArray()

    @Test
    fun uploads_are_webp_of_at_most_2000_px() {
        val encoded = assertNotNull(ImageCodec.encodeForUpload(png(3000, 1500)))
        assertEquals("webp", encoded.extension)
        assertEquals("RIFF", encoded.bytes.decodeToString(0, 4))
        val decoded = assertNotNull(ImageCodec.decode(encoded.bytes, 4000))
        assertEquals(2000 to 1000, decoded.width to decoded.height)
    }

    @Test
    fun gifs_stay_as_they_are_and_other_bytes_are_no_image() {
        val gif = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB), "gif", it) }.toByteArray()
        val encoded = assertNotNull(ImageCodec.encodeForUpload(gif))
        assertEquals("gif", encoded.extension)
        assertSame(gif, encoded.bytes)
        assertNull(ImageCodec.encodeForUpload("kein Bild".encodeToByteArray()))
    }

    @Test
    fun photos_are_turned_upright() {
        val jpeg = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(40, 20, BufferedImage.TYPE_INT_RGB), "jpg", it) }.toByteArray()
        // APP1 with EXIF orientation 6 (rotate 90° clockwise), right after the start marker.
        val exif = byteArrayOf(
            0xFF.toByte(), 0xE1.toByte(), 0, 34,
            'E'.code.toByte(), 'x'.code.toByte(), 'i'.code.toByte(), 'f'.code.toByte(), 0, 0,
            'I'.code.toByte(), 'I'.code.toByte(), 0x2A, 0, 8, 0, 0, 0,
            1, 0,
            0x12, 0x01, 3, 0, 1, 0, 0, 0, 6, 0, 0, 0,
            0, 0, 0, 0,
        )
        val rotated = jpeg.copyOfRange(0, 2) + exif + jpeg.copyOfRange(2, jpeg.size)
        val decoded = assertNotNull(ImageCodec.decode(rotated, 100))
        assertEquals(20 to 40, decoded.width to decoded.height)
    }

    @Test
    fun display_decoding_keeps_to_the_width() {
        val decoded = assertNotNull(ImageCodec.decode(png(1000, 500), 256))
        assertEquals(256 to 128, decoded.width to decoded.height)
    }
}
