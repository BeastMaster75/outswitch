package com.outswitch.accessibility

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityManager

object AccessibilityLiveness {
    const val MAX_HEARTBEAT_AGE_MS = 3 * 60 * 1000L

    fun isAlive(
        serviceEnabled: Boolean,
        heartbeat: Heartbeat?,
        currentBootCount: Int,
        nowUptimeMs: Long,
    ): Boolean {
        if (!serviceEnabled || heartbeat == null) return false
        if (heartbeat.bootCount != currentBootCount) return false
        val ageMs = nowUptimeMs - heartbeat.uptimeMs
        return nowUptimeMs >= heartbeat.uptimeMs && ageMs in 0L..MAX_HEARTBEAT_AGE_MS
    }
}

class AndroidAccessibilityLivenessProbe(
    private val context: Context,
    private val store: HeartbeatStore,
) : () -> Boolean {
    override fun invoke(): Boolean = isAlive()

    fun isAlive(): Boolean {
        val accessibilityManager = context.getSystemService(AccessibilityManager::class.java)
        val enabledServices = accessibilityManager
            ?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .orEmpty()
        val expectedComponent = ComponentName(context.packageName, AccessibilityModules.SERVICE_CLASS)
        val serviceEnabled = enabledServices.any { info ->
            val serviceInfo = info.resolveInfo?.serviceInfo
            val resolvedMatch = serviceInfo != null &&
                serviceInfo.packageName == expectedComponent.packageName &&
                serviceInfo.name == expectedComponent.className
            val idMatch = info.id?.let(ComponentName::unflattenFromString) == expectedComponent
            resolvedMatch || idMatch
        }
        val bootCount = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
        val nowUptimeMs = SystemClock.uptimeMillis()
        return AccessibilityLiveness.isAlive(
            serviceEnabled = serviceEnabled,
            heartbeat = store.read(),
            currentBootCount = bootCount,
            nowUptimeMs = nowUptimeMs,
        )
    }
}
