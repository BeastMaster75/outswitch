package com.outswitch.policy

data class ChromeRestrictions(
    val forceGoogleSafeSearch: Boolean,
    val forceYouTubeRestrict: Int,
    val incognitoModeAvailability: Int,
    val dnsOverHttpsMode: String,
    val urlBlocklistJson: String,
    val urlAllowlistJson: String,
)

interface DevicePolicyGateway {
    fun isDeviceOwnerApp(): Boolean

    fun isUninstallBlocked(packageName: String): Boolean
    fun setUninstallBlocked(packageName: String, uninstallBlocked: Boolean)

    fun getUserControlDisabledPackages(): List<String>
    fun setUserControlDisabledPackages(packages: List<String>)

    fun getAutoTimeEnabled(): Boolean
    fun setAutoTimeEnabled(enabled: Boolean)

    fun getAutoTimeZoneEnabled(): Boolean
    fun setAutoTimeZoneEnabled(enabled: Boolean)

    fun getUserRestrictions(): Set<String>
    fun addUserRestriction(restriction: String)
    fun clearUserRestriction(restriction: String)

    fun getGlobalPrivateDnsHost(): String?
    fun setGlobalPrivateDnsModeSpecifiedHost(host: String): Int

    fun isApplicationHidden(packageName: String): Boolean
    fun setApplicationHidden(packageName: String, hidden: Boolean): Boolean

    fun isPackageSuspended(packageName: String): Boolean
    fun setPackagesSuspended(packageNames: List<String>, suspended: Boolean): List<String>

    fun getApplicationRestrictions(packageName: String): ChromeRestrictions?
    fun setApplicationRestrictions(packageName: String, restrictions: ChromeRestrictions)
}
