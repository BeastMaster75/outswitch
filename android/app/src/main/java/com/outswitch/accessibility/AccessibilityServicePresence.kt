package com.outswitch.accessibility

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

/**
 * True when this APK declares the blocking service, even if the component is disabled. Without the
 * service nothing can ever lift the liveness penalty, so it must not be applied.
 */
class AccessibilityServicePresence(private val context: Context) : () -> Boolean {
    override fun invoke(): Boolean =
        try {
            context.packageManager.getServiceInfo(
                ComponentName(context.packageName, AccessibilityModules.SERVICE_CLASS),
                PackageManager.MATCH_DISABLED_COMPONENTS,
            )
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
}
