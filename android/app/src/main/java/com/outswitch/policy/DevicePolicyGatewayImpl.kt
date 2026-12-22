package com.outswitch.policy

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.UserManager
import android.util.Log
import com.outswitch.dpm.AdminReceiver

class DevicePolicyGatewayImpl(
    private val dpm: DevicePolicyManager,
    private val adminComponent: ComponentName,
) : DevicePolicyGateway {
    constructor(context: Context) : this(
        dpm = context.getSystemService(DevicePolicyManager::class.java)
            ?: error("DevicePolicyManager unavailable"),
        adminComponent = ComponentName(context, AdminReceiver::class.java),
    )

    override fun isDeviceOwnerApp(): Boolean =
        dpm.isDeviceOwnerApp(adminComponent.packageName)

    override fun isUninstallBlocked(packageName: String): Boolean =
        dpm.isUninstallBlocked(adminComponent, packageName)

    override fun setUninstallBlocked(packageName: String, uninstallBlocked: Boolean) {
        dpm.setUninstallBlocked(adminComponent, packageName, uninstallBlocked)
    }

    override fun getUserControlDisabledPackages(): List<String> =
        dpm.getUserControlDisabledPackages(adminComponent)

    override fun setUserControlDisabledPackages(packages: List<String>) {
        dpm.setUserControlDisabledPackages(adminComponent, packages)
    }

    override fun getAutoTimeEnabled(): Boolean =
        dpm.getAutoTimeEnabled(adminComponent)

    override fun setAutoTimeEnabled(enabled: Boolean) {
        dpm.setAutoTimeEnabled(adminComponent, enabled)
    }

    override fun getAutoTimeZoneEnabled(): Boolean =
        dpm.getAutoTimeZoneEnabled(adminComponent)

    override fun setAutoTimeZoneEnabled(enabled: Boolean) {
        dpm.setAutoTimeZoneEnabled(adminComponent, enabled)
    }

    override fun getUserRestrictions(): Set<String> {
        val bundle = dpm.getUserRestrictions(adminComponent)
        return bundle.keySet().filterTo(mutableSetOf()) { key -> bundle.getBoolean(key, false) }
    }

    override fun addUserRestriction(restriction: String) {
        require(restriction != UserManager.DISALLOW_CONFIG_VPN) {
            "DISALLOW_CONFIG_VPN must never be set"
        }
        dpm.addUserRestriction(adminComponent, restriction)
    }

    override fun clearUserRestriction(restriction: String) {
        dpm.clearUserRestriction(adminComponent, restriction)
    }

    override fun getGlobalPrivateDnsHost(): String? {
        if (dpm.getGlobalPrivateDnsMode(adminComponent) != DevicePolicyManager.PRIVATE_DNS_MODE_PROVIDER_HOSTNAME) {
            return null
        }
        return dpm.getGlobalPrivateDnsHost(adminComponent)
    }

    override fun setGlobalPrivateDnsModeSpecifiedHost(host: String): Int =
        dpm.setGlobalPrivateDnsModeSpecifiedHost(adminComponent, host)

    override fun isApplicationHidden(packageName: String): Boolean =
        dpm.isApplicationHidden(adminComponent, packageName)

    override fun setApplicationHidden(packageName: String, hidden: Boolean): Boolean =
        dpm.setApplicationHidden(adminComponent, packageName, hidden).also { changed ->
            // Not installed, or Android protects it (e.g. an active device admin).
            if (!changed) Log.w("DevicePolicyGateway", "Android refused to set hidden=$hidden for $packageName")
        }

    override fun isPackageSuspended(packageName: String): Boolean =
        try {
            dpm.isPackageSuspended(adminComponent, packageName)
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }

    override fun setPackagesSuspended(packageNames: List<String>, suspended: Boolean): List<String> =
        dpm.setPackagesSuspended(adminComponent, packageNames.toTypedArray(), suspended).toList()

    override fun getApplicationRestrictions(packageName: String): ChromeRestrictions? {
        val bundle = dpm.getApplicationRestrictions(adminComponent, packageName)
        if (bundle.keySet() != CHROME_RESTRICTION_KEYS) return null
        val dohMode = bundle.getString(KEY_DNS_OVER_HTTPS_MODE) ?: return null
        val urlBlocklistJson = bundle.getString(KEY_URL_BLOCKLIST) ?: return null
        val urlAllowlistJson = bundle.getString(KEY_URL_ALLOWLIST) ?: return null
        return ChromeRestrictions(
            forceGoogleSafeSearch = bundle.getBoolean(KEY_FORCE_GOOGLE_SAFE_SEARCH),
            forceYouTubeRestrict = bundle.getInt(KEY_FORCE_YOUTUBE_RESTRICT),
            incognitoModeAvailability = bundle.getInt(KEY_INCOGNITO_MODE_AVAILABILITY),
            dnsOverHttpsMode = dohMode,
            urlBlocklistJson = urlBlocklistJson,
            urlAllowlistJson = urlAllowlistJson,
        )
    }

    override fun setApplicationRestrictions(packageName: String, restrictions: ChromeRestrictions) {
        // Android Chrome ignores array extras on URL lists and requires JSON-encoded strings via putString.
        val bundle = Bundle().apply {
            putBoolean(KEY_FORCE_GOOGLE_SAFE_SEARCH, restrictions.forceGoogleSafeSearch)
            putInt(KEY_FORCE_YOUTUBE_RESTRICT, restrictions.forceYouTubeRestrict)
            putInt(KEY_INCOGNITO_MODE_AVAILABILITY, restrictions.incognitoModeAvailability)
            putString(KEY_DNS_OVER_HTTPS_MODE, restrictions.dnsOverHttpsMode)
            putString(KEY_URL_BLOCKLIST, restrictions.urlBlocklistJson)
            putString(KEY_URL_ALLOWLIST, restrictions.urlAllowlistJson)
        }
        dpm.setApplicationRestrictions(adminComponent, packageName, bundle)
    }

    private companion object {
        const val KEY_FORCE_GOOGLE_SAFE_SEARCH = "ForceGoogleSafeSearch"
        const val KEY_FORCE_YOUTUBE_RESTRICT = "ForceYouTubeRestrict"
        const val KEY_INCOGNITO_MODE_AVAILABILITY = "IncognitoModeAvailability"
        const val KEY_DNS_OVER_HTTPS_MODE = "DnsOverHttpsMode"
        const val KEY_URL_BLOCKLIST = "URLBlocklist"
        const val KEY_URL_ALLOWLIST = "URLAllowlist"

        val CHROME_RESTRICTION_KEYS = setOf(
            KEY_FORCE_GOOGLE_SAFE_SEARCH,
            KEY_FORCE_YOUTUBE_RESTRICT,
            KEY_INCOGNITO_MODE_AVAILABILITY,
            KEY_DNS_OVER_HTTPS_MODE,
            KEY_URL_BLOCKLIST,
            KEY_URL_ALLOWLIST,
        )
    }
}
