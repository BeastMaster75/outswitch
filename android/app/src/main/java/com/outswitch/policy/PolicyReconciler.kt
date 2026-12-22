package com.outswitch.policy

import android.app.admin.DevicePolicyManager
import android.os.UserManager
import com.outswitch.accessibility.AccessibilityModules
import com.outswitch.crypto.CanonicalJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant

class PolicyReconciler(
    private val gateway: DevicePolicyGateway,
    private val quarantineDetector: QuarantineDetector,
) {
    /** Returns `false` when Android could not set Private DNS (e.g. host unreachable); everything else is applied. */
    fun reconcile(
        activePolicy: Policy?,
        now: Instant,
        isAccessibilityAlive: Boolean,
        installedPackages: Set<String>,
        paired: Boolean,
    ): Boolean {
        // Schedules arrive in v0.2; parameter kept to stabilize signature.
        @Suppress("UNUSED_VARIABLE")
        val unusedNow = now

        reconcileSelfDefense()
        if (!paired) return true

        reconcileUserRestrictions(activePolicy)
        if (activePolicy == null) return true

        val dnsApplied = reconcilePrivateDns(activePolicy.baseline.privateDnsHost)
        reconcileHiddenPackages(
            hiddenPackages = activePolicy.baseline.hiddenPackages,
            allowedBrowsers = activePolicy.baseline.allowedBrowsers,
            allowedVpns = activePolicy.baseline.allowedVpns,
            installedPackages = installedPackages,
        )
        reconcileAccessibilityPenalty(
            accessibilityModules = activePolicy.baseline.accessibilityModules,
            isAccessibilityAlive = isAccessibilityAlive,
            installedPackages = installedPackages,
        )
        reconcileChromeRestrictions(activePolicy.baseline.chrome)
        return dnsApplied
    }

    private fun reconcileSelfDefense() {
        for (pkg in SELF_DEFENSE_PACKAGES) {
            if (!gateway.isUninstallBlocked(pkg)) {
                gateway.setUninstallBlocked(pkg, true)
            }
        }
        val currentDisabled = gateway.getUserControlDisabledPackages()
        if (currentDisabled.toSet() != SELF_DEFENSE_PACKAGE_SET) {
            gateway.setUserControlDisabledPackages(SELF_DEFENSE_PACKAGES)
        }
        if (!gateway.getAutoTimeEnabled()) {
            gateway.setAutoTimeEnabled(true)
        }
        if (!gateway.getAutoTimeZoneEnabled()) {
            gateway.setAutoTimeZoneEnabled(true)
        }
    }

    private fun reconcileUserRestrictions(activePolicy: Policy?) {
        val extras = activePolicy?.baseline?.userRestrictions?.toSet() ?: emptySet()
        val desired = (RestrictionFloor.RESTRICTION_FLOOR + extras) - UserManager.DISALLOW_CONFIG_VPN
        val current = gateway.getUserRestrictions()

        for (restriction in desired) {
            if (restriction !in current) {
                gateway.addUserRestriction(restriction)
            }
        }
        // Only a policy can say an extra restriction is no longer wanted.
        if (activePolicy == null) return
        for (restriction in current) {
            if (restriction !in desired && restriction !in RestrictionFloor.RESTRICTION_FLOOR) {
                gateway.clearUserRestriction(restriction)
            }
        }
    }

    private fun reconcilePrivateDns(privateDnsHost: String): Boolean {
        require(privateDnsHost in PolicyValidator.ALLOWED_PRIVATE_DNS_HOSTS) {
            "Private DNS host is not in allowlist: $privateDnsHost"
        }
        if (gateway.getGlobalPrivateDnsHost() == privateDnsHost) return true
        return gateway.setGlobalPrivateDnsModeSpecifiedHost(privateDnsHost) ==
            DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR
    }

    private fun reconcileHiddenPackages(
        hiddenPackages: List<String>,
        allowedBrowsers: List<String>,
        allowedVpns: List<String>,
        installedPackages: Set<String>,
    ) {
        val browsers = quarantineDetector.browsers()
        val vpns = quarantineDetector.vpns()
        val allowedBrowserSet = allowedBrowsers.toSet()
        val allowedVpnSet = allowedVpns.toSet()
        // A package that is both a browser and a VPN is hidden unless it is allowlisted as both (§4).
        val quarantined = (browsers + vpns).filterTo(mutableSetOf()) { pkg ->
            (pkg in browsers && pkg !in allowedBrowserSet) || (pkg in vpns && pkg !in allowedVpnSet)
        }
        // The allowlists only exempt from quarantine: hidden_packages always wins (§4).
        val desiredHidden = (hiddenPackages.toSet() + quarantined) - OUTSWITCH_PACKAGE
        for (pkg in installedPackages + browsers + vpns) {
            val shouldHide = pkg in desiredHidden
            if (gateway.isApplicationHidden(pkg) != shouldHide) {
                gateway.setApplicationHidden(pkg, shouldHide)
            }
        }
    }

    private fun reconcileAccessibilityPenalty(
        accessibilityModules: List<String>,
        isAccessibilityAlive: Boolean,
        installedPackages: Set<String>,
    ) {
        val guarded = AccessibilityModules.packagesFor(accessibilityModules)
        val desiredSuspended = if (isAccessibilityAlive) emptySet() else guarded
        for (pkg in AccessibilityModules.PACKAGE_BY_MODULE.values.toSet()) {
            if (pkg == OUTSWITCH_PACKAGE || pkg !in installedPackages) continue
            val shouldSuspend = pkg in desiredSuspended
            if (gateway.isPackageSuspended(pkg) != shouldSuspend) {
                gateway.setPackagesSuspended(listOf(pkg), shouldSuspend)
            }
        }
    }

    private fun reconcileChromeRestrictions(chrome: ChromeConfig) {
        val desired = ChromeRestrictions(
            forceGoogleSafeSearch = chrome.forceGoogleSafeSearch,
            forceYouTubeRestrict = chrome.forceYouTubeRestrict,
            incognitoModeAvailability = chrome.incognitoModeAvailability,
            dnsOverHttpsMode = chrome.dnsOverHttpsMode,
            urlBlocklistJson = encodeJsonStringArray(chrome.urlBlocklist),
            urlAllowlistJson = encodeJsonStringArray(chrome.urlAllowlist),
        )
        if (gateway.getApplicationRestrictions(CHROME_PACKAGE) != desired) {
            gateway.setApplicationRestrictions(CHROME_PACKAGE, desired)
        }
    }

    private fun encodeJsonStringArray(values: List<String>): String =
        CanonicalJson.canonicalize(JsonArray(values.map(::JsonPrimitive)))

    companion object {
        const val OUTSWITCH_PACKAGE = "com.outswitch"
        const val CHROME_PACKAGE = "com.android.chrome"

        private val SELF_DEFENSE_PACKAGES = listOf(OUTSWITCH_PACKAGE, CHROME_PACKAGE)
        private val SELF_DEFENSE_PACKAGE_SET = SELF_DEFENSE_PACKAGES.toSet()
    }
}
