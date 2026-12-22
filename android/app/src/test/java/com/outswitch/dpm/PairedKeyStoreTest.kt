package com.outswitch.dpm

import com.outswitch.crypto.TestVectors
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import java.util.Base64

class PairedKeyStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun keyFile(): File = File(tempFolder.root, PairedKeyStore.KEY_FILE_NAME)

    private fun vectorKeys(): Pair<String, String> {
        val ed = TestVectors.load().getValue("ed25519").jsonObject
        val a = ed.getValue("key_a").jsonObject.getValue("public_key_b64").jsonPrimitive.content
        val b = ed.getValue("key_b").jsonObject.getValue("public_key_b64").jsonPrimitive.content
        return a to b
    }

    @Test
    fun `first pair succeeds, persists with 0600 perms, and second pair is refused`() {
        val (keyAB64, keyBB64) = vectorKeys()
        val keyABytes = Base64.getDecoder().decode(keyAB64)
        val file = keyFile()
        val store = PairedKeyStore(file)

        assertFalse(store.isPaired())
        assertNull(store.readKey())

        val first = store.pairBase64(keyAB64)
        assertEquals(PairResult.Accepted, first)
        assertTrue(store.isPaired())
        assertArrayEquals(keyABytes, store.readKey())

        // Re-open from disk to confirm persistence.
        val reopened = PairedKeyStore(file)
        assertTrue(reopened.isPaired())
        assertArrayEquals(keyABytes, reopened.readKey())

        val perms = Files.getPosixFilePermissions(file.toPath())
        assertEquals(
            setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
            perms,
        )

        val second = reopened.pairBase64(keyBB64)
        assertEquals(PairResult.Refused(RefusalReason.ALREADY_PAIRED), second)
        assertArrayEquals(keyABytes, reopened.readKey())
    }

    @Test
    fun `rejects wrong key lengths`() {
        val store = PairedKeyStore(keyFile())
        assertEquals(PairResult.Refused(RefusalReason.INVALID_LENGTH), store.pair(ByteArray(0)))
        assertFalse(store.isPaired())

        for (len in listOf(1, 31, 33, 64)) {
            val bad = ByteArray(len) { 0x42 }
            assertEquals(PairResult.Refused(RefusalReason.INVALID_LENGTH), store.pair(bad))
            val badB64 = Base64.getEncoder().encodeToString(bad)
            assertEquals(PairResult.Refused(RefusalReason.INVALID_LENGTH), store.pairBase64(badB64))
            assertFalse(store.isPaired())
        }
    }

    @Test
    fun `rejects missing and invalid base64`() {
        val store = PairedKeyStore(keyFile())
        assertEquals(PairResult.Refused(RefusalReason.MISSING_KEY), store.pairBase64(null))
        assertEquals(PairResult.Refused(RefusalReason.MISSING_KEY), store.pairBase64(""))
        assertEquals(PairResult.Refused(RefusalReason.MISSING_KEY), store.pairBase64("   "))

        val (validB64, _) = vectorKeys()
        val unpadded = validB64.trimEnd('=')
        val urlSafe = validB64.replace('+', '-').replace('/', '_')
        for (bad in listOf("not-base64!!!", "abc", unpadded, urlSafe)) {
            assertEquals(
                "Expected INVALID_BASE64 for $bad",
                PairResult.Refused(RefusalReason.INVALID_BASE64),
                store.pairBase64(bad),
            )
            assertFalse(store.isPaired())
        }
    }
}
