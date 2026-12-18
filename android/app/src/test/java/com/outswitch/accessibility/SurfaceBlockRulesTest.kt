package com.outswitch.accessibility

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SurfaceBlockRulesTest {
    @Test
    fun `youtube_shorts enabled on YouTube package triggers for each signal id alone`() {
        val signalIds = SurfaceBlockRules.SIGNAL_VIEW_IDS.getValue(AccessibilityModules.YOUTUBE_SHORTS)
        assertEquals(3, signalIds.size)
        for (signalId in signalIds) {
            assertTrue(
                "Expected block for signalId=$signalId",
                SurfaceBlockRules.shouldBlock(
                    packageName = AccessibilityModules.YOUTUBE_PACKAGE,
                    enabledModules = listOf(AccessibilityModules.YOUTUBE_SHORTS),
                    hasViewId = { it == signalId },
                ),
            )
        }
    }

    @Test
    fun `instagram_reels enabled on Instagram package triggers for each signal id alone`() {
        val signalIds = SurfaceBlockRules.SIGNAL_VIEW_IDS.getValue(AccessibilityModules.INSTAGRAM_REELS)
        assertEquals(2, signalIds.size)
        for (signalId in signalIds) {
            assertTrue(
                "Expected block for signalId=$signalId",
                SurfaceBlockRules.shouldBlock(
                    packageName = AccessibilityModules.INSTAGRAM_PACKAGE,
                    enabledModules = listOf(AccessibilityModules.INSTAGRAM_REELS),
                    hasViewId = { it == signalId },
                ),
            )
        }
    }

    @Test
    fun `disabled youtube_shorts module does not block YouTube Shorts`() {
        assertFalse(
            SurfaceBlockRules.shouldBlock(
                packageName = AccessibilityModules.YOUTUBE_PACKAGE,
                enabledModules = listOf(AccessibilityModules.INSTAGRAM_REELS),
                hasViewId = { it == "com.google.android.youtube:id/reel_recycler" },
            ),
        )
    }

    @Test
    fun `disabled instagram_reels module does not block Instagram Reels`() {
        assertFalse(
            SurfaceBlockRules.shouldBlock(
                packageName = AccessibilityModules.INSTAGRAM_PACKAGE,
                enabledModules = listOf(AccessibilityModules.YOUTUBE_SHORTS),
                hasViewId = { it == "com.instagram.android:id/clips_viewer_view_pager" },
            ),
        )
    }

    @Test
    fun `enabled module does not block or probe view ids on other packages`() {
        val probedYoutube = mutableListOf<String>()
        assertFalse(
            SurfaceBlockRules.shouldBlock(
                packageName = AccessibilityModules.INSTAGRAM_PACKAGE,
                enabledModules = listOf(AccessibilityModules.YOUTUBE_SHORTS),
                hasViewId = { id ->
                    probedYoutube.add(id)
                    id == "com.google.android.youtube:id/reel_recycler"
                },
            ),
        )
        assertTrue(probedYoutube.isEmpty())

        val probedInstagram = mutableListOf<String>()
        assertFalse(
            SurfaceBlockRules.shouldBlock(
                packageName = AccessibilityModules.YOUTUBE_PACKAGE,
                enabledModules = listOf(AccessibilityModules.INSTAGRAM_REELS),
                hasViewId = { id ->
                    probedInstagram.add(id)
                    id == "com.instagram.android:id/clips_viewer_view_pager"
                },
            ),
        )
        assertTrue(probedInstagram.isEmpty())
    }

    @Test
    fun `no signal id present returns false`() {
        assertFalse(
            SurfaceBlockRules.shouldBlock(
                packageName = AccessibilityModules.YOUTUBE_PACKAGE,
                enabledModules = listOf(AccessibilityModules.YOUTUBE_SHORTS, AccessibilityModules.INSTAGRAM_REELS),
                hasViewId = { false },
            ),
        )
        assertFalse(
            SurfaceBlockRules.shouldBlock(
                packageName = AccessibilityModules.INSTAGRAM_PACKAGE,
                enabledModules = listOf(AccessibilityModules.YOUTUBE_SHORTS, AccessibilityModules.INSTAGRAM_REELS),
                hasViewId = { false },
            ),
        )
    }

    @Test
    fun `null package unknown module or empty modules return false`() {
        assertFalse(
            SurfaceBlockRules.shouldBlock(
                packageName = null,
                enabledModules = listOf(AccessibilityModules.YOUTUBE_SHORTS),
                hasViewId = { true },
            ),
        )
        assertFalse(
            SurfaceBlockRules.shouldBlock(
                packageName = AccessibilityModules.YOUTUBE_PACKAGE,
                enabledModules = listOf("unknown_module"),
                hasViewId = { true },
            ),
        )
        assertFalse(
            SurfaceBlockRules.shouldBlock(
                packageName = AccessibilityModules.YOUTUBE_PACKAGE,
                enabledModules = emptyList(),
                hasViewId = { true },
            ),
        )
    }

    @Test
    fun `shouldAct enforces 1000ms debounce interval`() {
        assertEquals(1000L, SurfaceBlockRules.MIN_BLOCK_INTERVAL_MS)
        assertTrue(SurfaceBlockRules.shouldAct(lastActionUptimeMs = null, nowUptimeMs = 0L))
        assertFalse(SurfaceBlockRules.shouldAct(lastActionUptimeMs = 1000L, nowUptimeMs = 1999L))
        assertTrue(SurfaceBlockRules.shouldAct(lastActionUptimeMs = 1000L, nowUptimeMs = 2000L))
        assertTrue(SurfaceBlockRules.shouldAct(lastActionUptimeMs = 1000L, nowUptimeMs = 2500L))
    }
}
