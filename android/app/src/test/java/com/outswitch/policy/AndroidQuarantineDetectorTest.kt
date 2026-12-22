package com.outswitch.policy

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.content.pm.ServiceInfo
import android.net.VpnService
import androidx.test.core.app.ApplicationProvider
import com.outswitch.dpm.AdminReceiver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class AndroidQuarantineDetectorTest {
    private val packageManager = ApplicationProvider.getApplicationContext<Context>().packageManager
    private val shadow = shadowOf(packageManager)
    private val detector = AndroidQuarantineDetector(packageManager)

    private fun addActivity(pkg: String, filter: IntentFilter) {
        val component = ComponentName(pkg, "$pkg.Main")
        shadow.addActivityIfNotPresent(component)
        shadow.addIntentFilterForActivity(component, filter.apply { addCategory(Intent.CATEGORY_DEFAULT) })
    }

    private fun webFilter(host: String?) = IntentFilter(Intent.ACTION_VIEW).apply {
        addCategory(Intent.CATEGORY_BROWSABLE)
        addDataScheme("https")
        host?.let { addDataAuthority(it, null) }
    }

    @Test
    fun `browsers are found by any-host links or the browser category, and deep-link apps are not`() {
        addActivity("com.any.browser", webFilter(host = null))
        addActivity("com.reddit.app", webFilter(host = "www.reddit.com"))
        addActivity(
            "com.category.browser",
            IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_APP_BROWSER) },
        )

        assertEquals(setOf("com.any.browser", "com.category.browser"), detector.browsers())
    }

    @Test
    fun `a hidden browser is still found, so the next reconcile does not unhide it`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val admin = ComponentName(context, AdminReceiver::class.java)
        val dpm = context.getSystemService(DevicePolicyManager::class.java)
        shadowOf(dpm).setDeviceOwner(admin)
        addActivity("com.any.browser", webFilter(host = null))

        assertTrue(dpm.setApplicationHidden(admin, "com.any.browser", true))

        assertEquals(setOf("com.any.browser"), detector.browsers())
    }

    /** Robolectric returns disabled components whatever the flags, so the query is replaced here. */
    @Test
    fun `a disabled app is matched, but a disabled component in an enabled app is not`() {
        fun activityOf(pkg: String, appEnabled: Boolean) = ResolveInfo().apply {
            activityInfo = ActivityInfo().apply {
                packageName = pkg
                applicationInfo = ApplicationInfo().apply { enabled = appEnabled }
            }
        }

        val matched = detector.matches(Intent()) { _, flags ->
            if (flags and PackageManager.MATCH_DISABLED_COMPONENTS == 0) {
                emptyList()
            } else {
                listOf(activityOf("com.disabled.browser", false), activityOf("com.enabled.app", true))
            }
        }

        assertEquals(listOf("com.disabled.browser"), matched.map { it.activityInfo.packageName })
    }

    @Test
    fun `only services protected by BIND_VPN_SERVICE count as VPNs`() {
        for ((pkg, permission) in listOf("com.real.vpn" to Manifest.permission.BIND_VPN_SERVICE, "com.fake.vpn" to null)) {
            val component = ComponentName(pkg, "$pkg.Service")
            shadow.addOrUpdateService(
                ServiceInfo().apply {
                    packageName = pkg
                    name = component.className
                    this.permission = permission
                },
            )
            shadow.addIntentFilterForService(component, IntentFilter(VpnService.SERVICE_INTERFACE))
        }

        assertEquals(setOf("com.real.vpn"), detector.vpns())
    }
}
