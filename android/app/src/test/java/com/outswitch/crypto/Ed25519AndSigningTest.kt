package com.outswitch.crypto

import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class Ed25519AndSigningTest {
    @Test
    fun `ed25519 keys verify RFC 8032 empty message signature with key_a and reject key_b`() {
        val vectors = TestVectors.load()
        val ed = vectors.getValue("ed25519").jsonObject
        val keyA = ed.getValue("key_a").jsonObject
        val keyB = ed.getValue("key_b").jsonObject

        val keyABytes = Base64.getDecoder().decode(keyA.getValue("public_key_b64").jsonPrimitive.content)
        val keyBBytes = Base64.getDecoder().decode(keyB.getValue("public_key_b64").jsonPrimitive.content)
        assertArrayEquals(TestVectors.hexToBytes(keyA.getValue("public_key_hex").jsonPrimitive.content), keyABytes)
        assertArrayEquals(TestVectors.hexToBytes(keyB.getValue("public_key_hex").jsonPrimitive.content), keyBBytes)

        val sig = TestVectors.hexToBytes(
            ed.getValue("rfc8032_test1_empty_message_signature_hex").jsonPrimitive.content,
        )
        assertTrue(Ed25519Verifier(keyABytes).verify(ByteArray(0), sig))
        assertFalse(Ed25519Verifier(keyBBytes).verify(ByteArray(0), sig))
    }

    @Test
    fun `every valid signing vector verifies and fails under tampering or wrong key`() {
        val vectors = TestVectors.load()
        val ed = vectors.getValue("ed25519").jsonObject
        val keyABytes = Base64.getDecoder().decode(
            ed.getValue("key_a").jsonObject.getValue("public_key_b64").jsonPrimitive.content,
        )
        val keyBBytes = Base64.getDecoder().decode(
            ed.getValue("key_b").jsonObject.getValue("public_key_b64").jsonPrimitive.content,
        )
        val verifierA = Ed25519Verifier(keyABytes)
        val verifierB = Ed25519Verifier(keyBBytes)

        val validCases = vectors.getValue("signing").jsonObject.getValue("valid").jsonArray
        assertTrue(validCases.isNotEmpty())

        for (entry in validCases) {
            val obj = entry.jsonObject
            val name = obj.getValue("name").jsonPrimitive.content
            val method = obj.getValue("method").jsonPrimitive.content
            val path = obj.getValue("path").jsonPrimitive.content
            val timestamp = obj.getValue("timestamp").jsonPrimitive.content
            val nonce = obj.getValue("nonce").jsonPrimitive.content
            val bodyBytes = obj.getValue("body_utf8").jsonPrimitive.content.toByteArray(Charsets.UTF_8)
            val expectedBodyHash = obj.getValue("body_sha256").jsonPrimitive.content
            val expectedMessage = obj.getValue("signed_message").jsonPrimitive.content
            val signature = Base64.getDecoder().decode(obj.getValue("signature_b64").jsonPrimitive.content)

            assertEquals("body_sha256 mismatch for $name", expectedBodyHash, Hashing.sha256Hex(bodyBytes))
            val builtMessage = RequestSignature.buildSignedMessage(method, path, timestamp, nonce, bodyBytes)
            assertEquals("signed_message mismatch for $name", expectedMessage, builtMessage)

            val msgBytes = builtMessage.toByteArray(Charsets.UTF_8)
            assertTrue("Expected key_a verify for $name", verifierA.verify(msgBytes, signature))
            assertFalse("Expected key_b reject for $name", verifierB.verify(msgBytes, signature))

            val tamperedBody = if (bodyBytes.isEmpty()) {
                byteArrayOf(0x20)
            } else {
                bodyBytes.copyOf().also { it[0] = (it[0].toInt() xor 0x01).toByte() }
            }
            val tamperedBodyMsg = RequestSignature.buildSignedMessage(
                method,
                path,
                timestamp,
                nonce,
                tamperedBody,
            ).toByteArray(Charsets.UTF_8)
            assertFalse("Expected flipped body byte rejection for $name", verifierA.verify(tamperedBodyMsg, signature))

            val tamperedPathMsg = RequestSignature.buildSignedMessage(
                method,
                "$path/tampered",
                timestamp,
                nonce,
                bodyBytes,
            ).toByteArray(Charsets.UTF_8)
            assertFalse("Expected changed path rejection for $name", verifierA.verify(tamperedPathMsg, signature))
        }
    }

    @Test
    fun `every invalid signing vector is rejected`() {
        val vectors = TestVectors.load()
        val invalidCases = vectors.getValue("signing").jsonObject.getValue("invalid").jsonArray
        assertTrue(invalidCases.isNotEmpty())

        for (entry in invalidCases) {
            val obj = entry.jsonObject
            val name = obj.getValue("name").jsonPrimitive.content
            val pubkey = Base64.getDecoder().decode(obj.getValue("public_key_b64").jsonPrimitive.content)
            val msg = obj.getValue("signed_message").jsonPrimitive.content.toByteArray(Charsets.UTF_8)
            val sig = Base64.getDecoder().decode(obj.getValue("signature_b64").jsonPrimitive.content)
            val expectedValid = obj.getValue("expected_valid").jsonPrimitive.boolean

            assertEquals("Invalid case $name mismatch", expectedValid, Ed25519Verifier(pubkey).verify(msg, sig))
        }
    }
}
