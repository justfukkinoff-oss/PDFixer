package com.pdfixer.app.engine.ai

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class ImageChatPayloadTest {

    private val service = OpenAiCompatibleAiService()

    @Test
    fun textPayloadKeepsPlainStringContent() {
        val payload = service.buildChatPayload("text-model", "system prompt", "Fix this", emptyList())
        val root = JsonParser.parseString(payload.toString()).asJsonObject
        assertEquals("text-model", root.get("model").asString)
        assertTrue(root.get("stream").asBoolean)
        val messages = root.getAsJsonArray("messages")
        assertEquals("system", messages[0].asJsonObject.get("role").asString)
        val user = messages[1].asJsonObject
        assertEquals("user", user.get("role").asString)
        assertTrue(user.get("content").isJsonPrimitive)
        assertEquals("Fix this", user.get("content").asString)
    }

    @Test
    fun imagePayloadUsesStandardDataUrlAndMatchesBytes() {
        val images = listOf(
            byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 1, 2, 3),
            byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x7F),
            byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x00, 0x11),
        )
        val payload = service.buildChatPayload("vision-model", "describe", "Look at this page", images)
        val root = JsonParser.parseString(payload.toString()).asJsonObject
        assertEquals("vision-model", root.get("model").asString)
        val user = root.getAsJsonArray("messages")[1].asJsonObject
        val content = user.getAsJsonArray("content")
        assertEquals(4, content.size())
        assertEquals("text", content[0].asJsonObject.get("type").asString)
        assertEquals("Look at this page", content[0].asJsonObject.get("text").asString)
        for ((index, jpeg) in images.withIndex()) {
            val part = content[index + 1].asJsonObject
            assertEquals("image_url", part.get("type").asString)
            val url = part.getAsJsonObject("image_url").get("url").asString
            val prefix = "data:image/jpeg;base64,"
            assertTrue(url.startsWith(prefix))
            val decoded = Base64.getDecoder().decode(url.removePrefix(prefix))
            assertTrue(decoded.contentEquals(jpeg))
        }
    }

    @Test
    fun largeImageBase64RoundTripsInsideJson() {
        val image = ByteArray(300_001) { index -> ((index * 31 + 7) and 0xFF).toByte() }
        image[0] = 0xFF.toByte()
        image[1] = 0xD8.toByte()
        val payload = service.buildChatPayload("vision", "sys", "desc", listOf(image))
        val root = JsonParser.parseString(payload.toString()).asJsonObject
        val url = root.getAsJsonArray("messages")[1].asJsonObject
            .getAsJsonArray("content")[1].asJsonObject
            .getAsJsonObject("image_url").get("url").asString
        val decoded = Base64.getDecoder().decode(url.removePrefix("data:image/jpeg;base64,"))
        assertTrue(decoded.contentEquals(image))
    }
}
