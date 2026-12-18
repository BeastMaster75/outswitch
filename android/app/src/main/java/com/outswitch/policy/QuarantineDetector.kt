package com.outswitch.policy

import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import android.net.VpnService
import android.os.Build
import java.util.UUID

interface QuarantineDetector {
    fun browsers(): Set<String>
    fun vpns(): Set<String>
}

class AndroidQuarantineDetector(
    private val packageManager: PackageManager,
) : QuarantineDetector {
    override fun browsers(): Set<String> {
        // A fresh random UUID host cannot be pre-registered by any app, so only browsers
        // resolve it; a fixed host would also match deep-link apps (architecture.md §4).
        val viewIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://${UUID.randomUUID()}.invalid/"))
            .addCategory(Intent.CATEGORY_BROWSABLE)
        val browserCategoryIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_BROWSER)
        val resolved = queryActivities(viewIntent) + queryActivities(browserCategoryIntent)
        return resolved.mapTo(mutableSetOf()) { it.activityInfo.packageName }
    }

    override fun vpns(): Set<String> {
        val services = queryServices(Intent(VpnService.SERVICE_INTERFACE))
        return services
            .filter { it.serviceInfo.permission == android.Manifest.permission.BIND_VPN_SERVICE }
            .mapTo(mutableSetOf()) { it.serviceInfo.packageName }
    }

    private fun queryActivities(intent: Intent): List<ResolveInfo> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.queryIntentActivities(
                intent,
                PackageManager.ResolveInfoFlags.of(QUERY_FLAGS.toLong()),
            )
        } else {
            @Suppress("DEPRECATION")
            packageManager.queryIntentActivities(intent, QUERY_FLAGS)
        }

    private fun queryServices(intent: Intent): List<ResolveInfo> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.queryIntentServices(
                intent,
                PackageManager.ResolveInfoFlags.of(QUERY_FLAGS.toLong()),
            )
        } else {
            @Suppress("DEPRECATION")
            packageManager.queryIntentServices(intent, QUERY_FLAGS)
        }

    private companion object {
        // MATCH_UNINSTALLED_PACKAGES: once a browser is hidden it no longer resolves intents
        // without this flag, and the next reconcile would stop seeing it and unhide it.
        const val QUERY_FLAGS = PackageManager.MATCH_ALL or PackageManager.MATCH_UNINSTALLED_PACKAGES
    }
}
