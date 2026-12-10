package com.outswitch.crypto

import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CanonicalJsonTest {
    @Test
    fun `matches every canonical_json test vector and policy_hash`() {
        val vectors = TestVectors.load()
        val cases = vectors.getValue("canonical_json").jsonArray
        assertTrue("Expected non-empty canonical_json cases", cases.isNotEmpty())

        for (entry in cases) {
            val obj = entry.jsonObject
            val name = obj.getValue("name").jsonPrimitive.content
            val input = obj.getValue("input")
            val expectedCanonical = obj.getValue("canonical_json").jsonPrimitive.content
            val expectedHash = obj.getValue("policy_hash").jsonPrimitive.content

            val actualCanonical = CanonicalJson.canonicalize(input)
            assertEquals("canonical_json mismatch for $name", expectedCanonical, actualCanonical)

            val actualFromRaw = CanonicalJson.canonicalize(input.toString())
            assertEquals("raw parse canonical_json mismatch for $name", expectedCanonical, actualFromRaw)

            val actualHash = CanonicalJson.policyHash(input.toString())
            assertEquals("policy_hash mismatch for $name", expectedHash, actualHash)
        }
    }

    @Test
    fun `rejects floats and scientific notation`() {
        val floatInputs = listOf(
            """{"x":1.5}""",
            """{"x":1.0}""",
            """{"x":1e3}""",
            """{"x":1E-2}""",
            """[0, 2.5]""",
            """{"nested":{"ok":1,"bad":0.0}}""",
        )
        for (raw in floatInputs) {
            val threw = runCatching { CanonicalJson.canonicalize(raw) }.isFailure
            assertTrue("Expected float rejection for $raw", threw)
        }
    }

    @Test
    fun `emits raw non-ascii and does not escape angle brackets or ampersand`() {
        val input = """{"s":"\u003cscript\u003e & \u00e9 \u2713"}"""
        assertEquals("""{"s":"<script> & é ✓"}""", CanonicalJson.canonicalize(input))
    }

    @Test
    fun `escapes control characters and quotes properly`() {
        val input = """{"c":"\b\f\n\r\t\u0000\u001f\"\\"}"""
        assertEquals("""{"c":"\b\f\n\r\t\u0000\u001f\"\\"}""", CanonicalJson.canonicalize(input))
    }

    @Test
    fun `sorts keys by unicode code point including supplementary characters`() {
        val bmpPrivateUse = "\uE000"
        val supplementary = "\uD83D\uDE00" // U+1F600
        val input = """{"$supplementary":1,"$bmpPrivateUse":2,"a":3}"""
        assertEquals("""{"a":3,"$bmpPrivateUse":2,"$supplementary":1}""", CanonicalJson.canonicalize(input))
    }
}
