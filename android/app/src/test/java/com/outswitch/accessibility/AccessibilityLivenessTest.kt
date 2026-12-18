package com.outswitch.accessibility

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AccessibilityLivenessTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `isAlive returns true at age 0 and at exact 180000 ms bound`() {
        val hb = Heartbeat(uptimeMs = 10_000L, bootCount = 7)
        assertTrue(
            AccessibilityLiveness.isAlive(
                serviceEnabled = true,
                heartbeat = hb,
                currentBootCount = 7,
                nowUptimeMs = 10_000L,
            ),
        )
        assertTrue(
            AccessibilityLiveness.isAlive(
                serviceEnabled = true,
                heartbeat = hb,
                currentBootCount = 7,
                nowUptimeMs = 10_000L + AccessibilityLiveness.MAX_HEARTBEAT_AGE_MS,
            ),
        )
    }

    @Test
    fun `isAlive returns false at 180001 ms`() {
        val hb = Heartbeat(uptimeMs = 10_000L, bootCount = 7)
        assertFalse(
            AccessibilityLiveness.isAlive(
                serviceEnabled = true,
                heartbeat = hb,
                currentBootCount = 7,
                nowUptimeMs = 10_000L + AccessibilityLiveness.MAX_HEARTBEAT_AGE_MS + 1L,
            ),
        )
    }

    @Test
    fun `isAlive returns false when service is not enabled`() {
        val hb = Heartbeat(uptimeMs = 10_000L, bootCount = 7)
        assertFalse(
            AccessibilityLiveness.isAlive(
                serviceEnabled = false,
                heartbeat = hb,
                currentBootCount = 7,
                nowUptimeMs = 10_000L,
            ),
        )
    }

    @Test
    fun `isAlive returns false with null heartbeat`() {
        assertFalse(
            AccessibilityLiveness.isAlive(
                serviceEnabled = true,
                heartbeat = null,
                currentBootCount = 7,
                nowUptimeMs = 10_000L,
            ),
        )
    }

    @Test
    fun `isAlive returns false when boot count differs`() {
        val hb = Heartbeat(uptimeMs = 10_000L, bootCount = 7)
        assertFalse(
            AccessibilityLiveness.isAlive(
                serviceEnabled = true,
                heartbeat = hb,
                currentBootCount = 8,
                nowUptimeMs = 10_000L,
            ),
        )
    }

    @Test
    fun `isAlive returns false when heartbeat uptime is in the future`() {
        val hb = Heartbeat(uptimeMs = 10_001L, bootCount = 7)
        assertFalse(
            AccessibilityLiveness.isAlive(
                serviceEnabled = true,
                heartbeat = hb,
                currentBootCount = 7,
                nowUptimeMs = 10_000L,
            ),
        )
    }

    @Test
    fun `FileHeartbeatStore round-trips, clears to null, and returns null on corrupt file`() {
        val store = FileHeartbeatStore.forFilesDir(tempFolder.root)
        assertNull(store.read())

        val first = Heartbeat(uptimeMs = 123_456L, bootCount = 42)
        store.write(first)
        assertEquals(first, store.read())

        val second = Heartbeat(uptimeMs = 200_000L, bootCount = 43)
        store.write(second)
        assertEquals(second, store.read())

        store.clear()
        assertNull(store.read())

        val rawFile = File(tempFolder.root, "accessibility_heartbeat")
        rawFile.writeText("not-a-number 42")
        assertNull(store.read())

        rawFile.writeText("123456")
        assertNull(store.read())

        rawFile.writeText("123456 42 extra")
        assertNull(store.read())

        rawFile.writeText("123456 not-an-int")
        assertNull(store.read())
    }
}
