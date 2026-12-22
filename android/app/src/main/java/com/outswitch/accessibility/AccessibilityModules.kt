package com.outswitch.accessibility

import android.content.ComponentName
import android.content.Context

/** The `accessibility_modules` values the phone understands and the app each one guards. */
object AccessibilityModules {
    const val INSTAGRAM_REELS = "instagram_reels"
    const val YOUTUBE_SHORTS = "youtube_shorts"

    const val INSTAGRAM_PACKAGE = "com.instagram.android"
    const val YOUTUBE_PACKAGE = "com.google.android.youtube"

    /** Fully qualified class name of the blocking service, used to match the enabled-services list. */
    const val SERVICE_CLASS = "com.outswitch.accessibility.OutswitchAccessibilityService"

    fun serviceComponent(context: Context) = ComponentName(context.packageName, SERVICE_CLASS)

    val PACKAGE_BY_MODULE: Map<String, String> = mapOf(
        INSTAGRAM_REELS to INSTAGRAM_PACKAGE,
        YOUTUBE_SHORTS to YOUTUBE_PACKAGE,
    )

    /** Packages guarded by the given modules; unknown module names are ignored. */
    fun packagesFor(modules: Collection<String>): Set<String> =
        modules.mapNotNullTo(mutableSetOf()) { PACKAGE_BY_MODULE[it] }
}
