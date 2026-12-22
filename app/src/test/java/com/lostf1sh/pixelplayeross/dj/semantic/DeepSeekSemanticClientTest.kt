package com.lostf1sh.pixelplayeross.dj.semantic

import com.lostf1sh.pixelplayeross.dj.data.semantic.DeepSeekConfig
import com.lostf1sh.pixelplayeross.dj.data.semantic.DeepSeekSemanticClient
import com.lostf1sh.pixelplayeross.dj.data.semantic.SemanticTrackInput
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DeepSeekSemanticClientTest {

    private val client = DeepSeekSemanticClient()

    @Test
    fun `buildRequestPayload disables thinking on DeepSeek endpoint and omits it on custom endpoints`() {
        val tracks = listOf(
            SemanticTrackInput(
                songId = "s1",
                title = "06. Balli Aur Mein - Talha Anjum",
                artist = "Talha Anjum",
                filename = "06. Balli Aur Mein.mp3",
                durationSec = 240,
                bpm = 96,
                energy = 0.52f
            )
        )

        val deepSeekBody = client.buildRequestPayload(
            tracks = tracks,
            model = DeepSeekConfig.DEFAULT_MODEL,
            endpoint = "https://api.deepseek.com/chat/completions"
        )
        assertTrue("\"model\":\"deepseek-flash\"" in deepSeekBody)
        assertTrue("\"response_format\":{\"type\":\"json_object\"}" in deepSeekBody)
        assertTrue("\"thinking\":{\"type\":\"disabled\"}" in deepSeekBody)
        assertTrue("\"max_tokens\":6144" in deepSeekBody)

        val customBody = client.buildRequestPayload(
            tracks = tracks,
            model = "deepseek/deepseek-flash",
            endpoint = "https://openrouter.ai/api/v1/chat/completions"
        )
        assertFalse("\"thinking\"" in customBody)
    }

    @Test
    fun `parseChatCompletionResponse parses fenced json clamps scores and rejects blank content`() {
        val fence = "`".repeat(3)
        val rawValid = """
            {
              "choices": [
                {
                  "message": {
                    "content": "${fence}json\n{\"tracks\":[{\"id\":\"s1\",\"cleanTitle\":\"Balli Aur Mein\",\"cleanArtist\":\"Talha Anjum\",\"language\":\"Urdu\",\"genre\":\"Desi Hip-Hop\",\"subgenre\":\"Melodic Sad Rap\",\"moodTags\":[\"Melancholic\",\"late-night\"],\"isMusicTrack\":true,\"lateNight\":1.4,\"focus\":-0.2,\"groove\":0.42,\"peak\":0.18},{\"id\":\"clip1\",\"cleanTitle\":\"BTRecv03\",\"cleanArtist\":\"\",\"language\":\"\",\"genre\":\"SFX\",\"subgenre\":\"\",\"moodTags\":[],\"isMusicTrack\":false,\"lateNight\":0.5,\"focus\":0.5,\"groove\":0.5,\"peak\":0.5}]}\n${fence}"
                  }
                }
              ]
            }
        """.trimIndent()

        val parsed = client.parseChatCompletionResponse(rawValid)
        assertTrue(parsed.isSuccess, "Expected parse success: ${parsed.exceptionOrNull()}")
        val items = parsed.getOrThrow()
        assertEquals(2, items.size)
        assertEquals("s1", items[0].songId)
        assertEquals("Balli Aur Mein", items[0].cleanTitle)
        assertEquals(listOf("melancholic", "late-night"), items[0].moodTags)
        assertEquals(1.0f, items[0].lateNightScore)
        assertEquals(0.0f, items[0].focusScore)
        assertTrue(items[0].isMusicTrack)
        assertFalse(items[1].isMusicTrack)

        val rawBlank = """{"choices":[{"message":{"content":"   \n  "}}]}"""
        val blankResult = client.parseChatCompletionResponse(rawBlank)
        assertTrue(blankResult.isFailure, "Whitespace-only content must fail for retry")
    }
}
