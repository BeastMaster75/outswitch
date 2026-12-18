package com.outswitch.accessibility

object SurfaceBlockRules {
    /** View IDs that mark a Reels/Shorts surface, per module. Unconfirmed on a device: see docs. */
    val SIGNAL_VIEW_IDS: Map<String, List<String>> = mapOf(
        AccessibilityModules.YOUTUBE_SHORTS to listOf(
            "com.google.android.youtube:id/reel_recycler",
            "com.google.android.youtube:id/reel_player_page_container",
            "com.google.android.youtube:id/reel_watch_player",
        ),
        AccessibilityModules.INSTAGRAM_REELS to listOf(
            "com.instagram.android:id/clips_viewer_view_pager",
            "com.instagram.android:id/clips_viewer_container",
        ),
    )

    const val MIN_BLOCK_INTERVAL_MS = 1000L

    fun shouldBlock(
        packageName: String?,
        enabledModules: Collection<String>,
        hasViewId: (String) -> Boolean,
    ): Boolean {
        if (packageName == null) return false
        for (module in enabledModules) {
            if (AccessibilityModules.PACKAGE_BY_MODULE[module] != packageName) continue
            val signalIds = SIGNAL_VIEW_IDS[module] ?: continue
            if (signalIds.any(hasViewId)) return true
        }
        return false
    }

    fun shouldAct(lastActionUptimeMs: Long?, nowUptimeMs: Long): Boolean =
        lastActionUptimeMs == null || (nowUptimeMs - lastActionUptimeMs) >= MIN_BLOCK_INTERVAL_MS
}
