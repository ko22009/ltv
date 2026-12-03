package ru.lazytv

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/**
 * The player of cinemar.cc obfuscates its playlist: the token is a base64 JSON cut into parts, each part carrying
 * the count of characters moved from its head to its tail. A wrong reading of JS `substr(start, LENGTH)` still
 * produces text, so it has to be checked against a real answer of the site, not against itself.
 */
class KinogoDecodeTest {

    private fun liveToken(): String =
        javaClass.getResourceAsStream("/matrix-token.txt")!!.use { it.readBytes().toString(Charsets.UTF_8) }.trim()

    /** The live token of «Матрица» (1999): 16 voice-overs, the first one is the Mosfilm dub. */
    @Test
    fun decodesLiveMatrixToken() {
        val tracks = JSONArray(Kinogo.decodePjs(liveToken()))
        assertEquals(16, tracks.length())
        assertTrue(tracks.getJSONObject(0).getString("title").startsWith("Дубляж (Мосфильм)"))
        // the blob is what the player api is asked with: a voice-over without it would give no link
        assertTrue(tracks.getJSONObject(0).getString("data").length > 200)
    }

    /** A token built the way player.js builds it decodes back into the very JSON it was made of. */
    @Test
    fun roundTripOfObfuscatedParts() {
        // 60 bytes of UTF-8 give 80 base64 characters: two parts, both long enough to be obfuscated
        val prefix = "{\"id\":\"вектор\",\"n\":16,\"pad\":\""
        val suffix = "\"}"
        val payload = prefix + "z".repeat(60 - (prefix + suffix).toByteArray(Charsets.UTF_8).size) + suffix
        val blob = Base64.getEncoder().encodeToString(payload.toByteArray(Charsets.UTF_8))
        assertEquals(80, blob.length)
        val shift = 5
        val separator = '%'
        // inverse of the player's cut: head moved to the tail, filler and the shift digit added
        val encoded = blob.chunked(40).onEach { assertEquals(40, it.length) }.joinToString(separator.toString()) { clean ->
            val tail = clean.takeLast(shift)
            val head = clean.dropLast(shift)
            tail + "x".repeat(shift - 1) + "0" + head + "y".repeat(shift) + shift
        }
        val token = "#2" + separator.code.toString() + encoded
        assertEquals(payload, Kinogo.decodePjs(token))
    }

    /** A server answer that is not a token is refused instead of decoded into junk. */
    @Test(expected = IllegalArgumentException::class)
    fun refusesTextThatIsNoToken() {
        Kinogo.decodePjs("https://example.test/hls.m3u8")
    }
}