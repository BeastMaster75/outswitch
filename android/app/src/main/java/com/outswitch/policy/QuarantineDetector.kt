package com.outswitch.policy

import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import android.net.VpnService
import android.os.Build
import androidx.annotation.VisibleForTesting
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
        return listOf(viewIntent, browserCategoryIntent)
            .flatMap { matches(it, ::queryActivities) }
            .mapTo(mutableSetOf()) { it.activityInfo.packageName }
    }

    override fun vpns(): Set<String> {
        return matches(Intent(VpnService.SERVICE_INTERFACE), ::queryServices)
            .filter { it.serviceInfo.permission == android.Manifest.permission.BIND_VPN_SERVICE }
            .mapTo(mutableSetOf()) { it.serviceInfo.packageName }
    }

    /**
     * Enabled components, plus every component of a disabled app: that app can be enabled again in
     * Settings. A disabled component in an enabled app is that app's own choice and does not count.
     */
    @VisibleForTesting
    internal fun matches(intent: Intent, query: (Intent, Int) -> List<ResolveInfo>): List<ResolveInfo> =
        query(intent, QUERY_FLAGS) +
            query(intent, QUERY_FLAGS or PackageManager.MATCH_DISABLED_COMPONENTS).filter {
                !(it.activityInfo ?: it.serviceInfo).applicationInfo.enabled
            }

    private fun queryActivities(intent: Intent, flags: Int): List<ResolveInfo> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.queryIntentActivities(
                intent,
                PackageManager.ResolveInfoFlags.of(flags.toLong()),
            )
        } else {
            @Suppress("DEPRECATION")
            packageManager.queryIntentActivities(intent, flags)
        }

    private fun queryServices(intent: Intent, flags: Int): List<ResolveInfo> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.queryIntentServices(
                intent,
                PackageManager.ResolveInfoFlags.of(flags.toLong()),
            )
        } else {
            @Suppress("DEPRECATION")
            packageManager.queryIntentServices(intent, flags)
        }

    private companion object {
        // MATCH_UNINSTALLED_PACKAGES: once a browser is hidden it no longer resolves intents
        // without this flag, and the next reconcile would stop seeing it and unhide it.
        const val QUERY_FLAGS = PackageManager.MATCH_ALL or PackageManager.MATCH_UNINSTALLED_PACKAGES
    }
}
