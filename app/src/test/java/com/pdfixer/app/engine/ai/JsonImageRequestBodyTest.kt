package com.pdfixer.app.engine.ai

import okhttp3.MediaType.Companion.toMediaType
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class JsonImageRequestBodyTest {

    private val mediaType = "application/json; charset=utf-8".toMediaType()

    private fun template(imageCount: Int): String = buildString {
        append("{\"model\":\"vision\",\"messages\":[{\"role\":\"user\",\"content\":[{\"type\":\"text\",\"text\":\"Describe\"}")
        for (index in 0 until imageCount) {
            append(",{\"type\":\"image_url\",\"image_url\":{\"url\":\"")
            append(pdfixerImageToken(index))
            append("\"}}")
        }
        append("]}]}")
    }

    private fun expected(template: String, images: List<ByteArray>): String {
        var out = template
        for (index in images.indices) {
            out = out.replace(
                "\"${pdfixerImageToken(index)}\"",
                "\"data:image/jpeg;base64,${Base64.getEncoder().encodeToString(images[index])}\"",
            )
        }
        return out
    }

    @Test
    fun writesBase64ForAllPaddingCasesAndMatchesContentLength() {
        val images = listOf(
            byteArrayOf(0, 1, 2), // no padding
            byteArrayOf(0xFF.toByte(), 0xFE.toByte()), // one '='
            byteArrayOf(0x7F), // two '='
        )
        val source = template(images.size)
        val body = JsonWithImagesRequestBody(source, images, mediaType)
        val buffer = Buffer()
        body.writeTo(buffer)
        val written = buffer.readByteArray()
        val expectedText = expected(source, images)
        assertArrayEquals(expectedText.toByteArray(Charsets.UTF_8), written)
        assertEquals(written.size.toLong(), body.contentLength())
        assertTrue(String(written, Charsets.UTF_8).contains("data:image/jpeg;base64,AAEC"))
    }

    @Test
    fun writesLargeImageWithoutChangingJson() {
        val image = ByteArray(200_003) { index -> (index * 31 + 7).toByte() }
        val images = listOf(image)
        val source = template(1)
        val body = JsonWithImagesRequestBody(source, images, mediaType)
        val buffer = Buffer()
        body.writeTo(buffer)
        val written = buffer.readByteArray()
        val expectedText = expected(source, images)
        assertArrayEquals(expectedText.toByteArray(Charsets.UTF_8), written)
        assertEquals(written.size.toLong(), body.contentLength())
    }

    @Test
    fun contentTypeIsJson() {
        val body = JsonWithImagesRequestBody(template(1), listOf(byteArrayOf(1)), mediaType)
        assertEquals(mediaType, body.contentType())
    }
}
