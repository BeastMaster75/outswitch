package com.outswitch.policy

import android.os.UserManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class PolicyReconcilerTest {
    private val now = Instant.parse("2026-01-01T12:00:00Z")

    private fun samplePolicy(
        dnsHost: String = "family.adguard-dns.com",
        hiddenPackages: List<String> = listOf("com.zhiliaoapp.musically", "org.mozilla.firefox"),
        userRestrictions: List<String> = listOf(UserManager.DISALLOW_CONFIG_TETHERING),
        accessibilityModules: List<String> = listOf("instagram_reels"),
        allowedBrowsers: List<String> = listOf("com.android.chrome"),
        allowedVpns: List<String> = listOf("com.tailscale.ipn"),
    ): Policy = Policy(
        meta = PolicyMeta(schemaVersion = 1),
        friction = FrictionConfig(
            typingWords = 100,
            minTypingSeconds = 75,
            cooldownMinutes = 60,
            claimWindowMinutes = 15,
            breakGlassHours = 72,
            breakGlassClaimMinutes = 120,
        ),
        baseline = BaselineConfig(
            privateDnsHost = dnsHost,
            allowedBrowsers = allowedBrowsers,
            allowedVpns = allowedVpns,
            hiddenPackages = hiddenPackages,
            userRestrictions = userRestrictions,
            accessibilityModules = accessibilityModules,
            chrome = ChromeConfig(
                forceGoogleSafeSearch = true,
                forceYouTubeRestrict = 2,
                incognitoModeAvailability = 1,
                dnsOverHttpsMode = "off",
                urlBlocklist = listOf("tiktok.com", "youtube.com/shorts"),
                urlAllowlist = listOf("youtube.com/@educational"),
            ),
        ),
        schedules = emptyList(),
    )

    @Test
    fun `unpaired applies only self-defense`() {
        val gateway = FakeDevicePolicyGateway()
        val reconciler = PolicyReconciler(gateway, FakeQuarantineDetector())

        reconciler.reconcile(
            activePolicy = null,
            now = now,
            isAccessibilityAlive = false,
            installedPackages = setOf("com.outswitch", "com.android.chrome", "com.zhiliaoapp.musically"),
            paired = false,
        )

        assertTrue(gateway.isUninstallBlocked("com.outswitch"))
        assertTrue(gateway.isUninstallBlocked("com.android.chrome"))
        assertEquals(
            setOf("com.outswitch", "com.android.chrome"),
            gateway.getUserControlDisabledPackages().toSet(),
        )
        assertTrue(gateway.getAutoTimeEnabled())
        assertTrue(gateway.getAutoTimeZoneEnabled())
        assertTrue(gateway.getUserRestrictions().isEmpty())
        assertNull(gateway.getGlobalPrivateDnsHost())
        assertNull(gateway.getApplicationRestrictions("com.android.chrome"))
        assertFalse(gateway.isApplicationHidden("com.zhiliaoapp.musically"))
    }

    @Test
    fun `paired without policy applies self-defense and restriction floor only`() {
        val gateway = FakeDevicePolicyGateway()
        val reconciler = PolicyReconciler(gateway, FakeQuarantineDetector())

        reconciler.reconcile(
            activePolicy = null,
            now = now,
            isAccessibilityAlive = false,
            installedPackages = setOf("com.outswitch", "com.android.chrome"),
            paired = true,
        )

        assertTrue(gateway.isUninstallBlocked("com.outswitch"))
        assertTrue(gateway.isUninstallBlocked("com.android.chrome"))
        assertEquals(RestrictionFloor.RESTRICTION_FLOOR, gateway.getUserRestrictions())
        assertFalse(UserManager.DISALLOW_DEBUGGING_FEATURES in gateway.getUserRestrictions())
        assertFalse(UserManager.DISALLOW_CONFIG_VPN in gateway.getUserRestrictions())
        assertNull(gateway.getGlobalPrivateDnsHost())
        assertNull(gateway.getApplicationRestrictions("com.android.chrome"))
    }

    @Test
    fun `full policy applies all exact values including Chrome JSON string arrays`() {
        val gateway = FakeDevicePolicyGateway()
        val reconciler = PolicyReconciler(gateway, FakeQuarantineDetector())
        val policy = samplePolicy()

        reconciler.reconcile(
            activePolicy = policy,
            now = now,
            isAccessibilityAlive = false,
            installedPackages = setOf(
                "com.outswitch",
                "com.android.chrome",
                "com.zhiliaoapp.musically",
                "org.mozilla.firefox",
            ),
            paired = true,
        )

        assertEquals("family.adguard-dns.com", gateway.getGlobalPrivateDnsHost())
        assertEquals(
            RestrictionFloor.RESTRICTION_FLOOR + UserManager.DISALLOW_CONFIG_TETHERING,
            gateway.getUserRestrictions(),
        )
        assertTrue(gateway.isApplicationHidden("com.zhiliaoapp.musically"))
        assertTrue(gateway.isApplicationHidden("org.mozilla.firefox"))

        val chrome = gateway.getApplicationRestrictions("com.android.chrome")
        assertEquals(
            ChromeRestrictions(
                forceGoogleSafeSearch = true,
                forceYouTubeRestrict = 2,
                incognitoModeAvailability = 1,
                dnsOverHttpsMode = "off",
                urlBlocklistJson = """["tiktok.com","youtube.com/shorts"]""",
                urlAllowlistJson = """["youtube.com/@educational"]""",
            ),
            chrome,
        )
    }

    @Test
    fun `second run on unchanged state makes zero mutator calls`() {
        val gateway = FakeDevicePolicyGateway()
        val reconciler = PolicyReconciler(gateway, FakeQuarantineDetector())
        val policy = samplePolicy()
        val installed = setOf(
            "com.outswitch",
            "com.android.chrome",
            "com.zhiliaoapp.musically",
            "org.mozilla.firefox",
        )

        reconciler.reconcile(policy, now, false, installed, paired = true)
        assertTrue(gateway.mutatorCalls.isNotEmpty())

        gateway.mutatorCalls.clear()
        reconciler.reconcile(policy, now, false, installed, paired = true)
        assertEquals(emptyList<String>(), gateway.mutatorCalls)
    }

    @Test
    fun `removing a package from hidden_packages unhides it`() {
        val gateway = FakeDevicePolicyGateway()
        val reconciler = PolicyReconciler(gateway, FakeQuarantineDetector())
        val installed = setOf("com.outswitch", "com.android.chrome", "com.zhiliaoapp.musically", "org.mozilla.firefox")

        reconciler.reconcile(
            samplePolicy(hiddenPackages = listOf("com.zhiliaoapp.musically", "org.mozilla.firefox")),
            now,
            false,
            installed,
            paired = true,
        )
        assertTrue(gateway.isApplicationHidden("com.zhiliaoapp.musically"))
        assertTrue(gateway.isApplicationHidden("org.mozilla.firefox"))

        gateway.mutatorCalls.clear()
        reconciler.reconcile(
            samplePolicy(hiddenPackages = listOf("com.zhiliaoapp.musically")),
            now,
            false,
            installed,
            paired = true,
        )
        assertTrue(gateway.isApplicationHidden("com.zhiliaoapp.musically"))
        assertFalse(gateway.isApplicationHidden("org.mozilla.firefox"))
        assertEquals(listOf("setApplicationHidden:org.mozilla.firefox:false"), gateway.mutatorCalls)
    }

    @Test
    fun `removing an extra restriction clears it but never clears a floor restriction`() {
        val gateway = FakeDevicePolicyGateway()
        val reconciler = PolicyReconciler(gateway, FakeQuarantineDetector())
        val installed = setOf("com.outswitch", "com.android.chrome")

        reconciler.reconcile(
            samplePolicy(userRestrictions = listOf(UserManager.DISALLOW_CONFIG_TETHERING, UserManager.DISALLOW_FUN)),
            now,
            false,
            installed,
            paired = true,
        )
        assertTrue(UserManager.DISALLOW_CONFIG_TETHERING in gateway.getUserRestrictions())
        assertTrue(UserManager.DISALLOW_FUN in gateway.getUserRestrictions())

        gateway.mutatorCalls.clear()
        reconciler.reconcile(
            samplePolicy(userRestrictions = emptyList()),
            now,
            false,
            installed,
            paired = true,
        )
        assertEquals(RestrictionFloor.RESTRICTION_FLOOR, gateway.getUserRestrictions())
        assertEquals(
            setOf(
                "clearUserRestriction:${UserManager.DISALLOW_CONFIG_TETHERING}",
                "clearUserRestriction:${UserManager.DISALLOW_FUN}",
            ),
            gateway.mutatorCalls.toSet(),
        )
    }

    @Test
    fun `uninstalled package in hidden_packages is not touched then hidden after it appears`() {
        val gateway = FakeDevicePolicyGateway()
        val reconciler = PolicyReconciler(gateway, FakeQuarantineDetector())
        val policy = samplePolicy(hiddenPackages = listOf("com.zhiliaoapp.musically"))

        reconciler.reconcile(
            policy,
            now,
            false,
            installedPackages = setOf("com.outswitch", "com.android.chrome"),
            paired = true,
        )
        assertFalse(gateway.isApplicationHidden("com.zhiliaoapp.musically"))
        assertFalse(gateway.mutatorCalls.any { it.contains("com.zhiliaoapp.musically") })

        gateway.mutatorCalls.clear()
        reconciler.reconcile(
            policy,
            now,
            false,
            installedPackages = setOf("com.outswitch", "com.android.chrome", "com.zhiliaoapp.musically"),
            paired = true,
        )
        assertTrue(gateway.isApplicationHidden("com.zhiliaoapp.musically"))
        assertEquals(listOf("setApplicationHidden:com.zhiliaoapp.musically:true"), gateway.mutatorCalls)
    }

    @Test
    fun `never hides com_outswitch even if listed in hidden_packages`() {
        val gateway = FakeDevicePolicyGateway()
        val reconciler = PolicyReconciler(gateway, FakeQuarantineDetector())
        val policy = samplePolicy(hiddenPackages = listOf("com.outswitch", "com.zhiliaoapp.musically"))

        reconciler.reconcile(
            policy,
            now,
            false,
            installedPackages = setOf("com.outswitch", "com.android.chrome", "com.zhiliaoapp.musically"),
            paired = true,
        )

        assertFalse(gateway.isApplicationHidden("com.outswitch"))
        assertTrue(gateway.isApplicationHidden("com.zhiliaoapp.musically"))
    }

    @Test
    fun `unpaired ignores activePolicy and applies only self-defense`() {
        val gateway = FakeDevicePolicyGateway()
        val reconciler = PolicyReconciler(gateway, FakeQuarantineDetector())

        reconciler.reconcile(
            samplePolicy(),
            now,
            false,
            installedPackages = setOf("com.outswitch", "com.android.chrome", "com.zhiliaoapp.musically"),
            paired = false,
        )

        assertTrue(gateway.getUserRestrictions().isEmpty())
        assertNull(gateway.getGlobalPrivateDnsHost())
        assertNull(gateway.getApplicationRestrictions("com.android.chrome"))
        assertFalse(gateway.isApplicationHidden("com.zhiliaoapp.musically"))
    }

    @Test
    fun `non-allowlisted browser is hidden and allowlisted browser stays visible`() {
        val gateway = FakeDevicePolicyGateway()
        val detector = FakeQuarantineDetector(
            browsers = setOf("org.mozilla.firefox", "com.android.chrome"),
        )
        val reconciler = PolicyReconciler(gateway, detector)
        // com.android.chrome is allowlisted but currently hidden: quarantine must unhide it.
        gateway.setApplicationHidden("com.android.chrome", true)
        gateway.mutatorCalls.clear()

        reconciler.reconcile(
            samplePolicy(hiddenPackages = emptyList()),
            now,
            false,
            installedPackages = setOf("com.outswitch", "com.android.chrome", "org.mozilla.firefox"),
            paired = true,
        )

        assertTrue(gateway.isApplicationHidden("org.mozilla.firefox"))
        assertFalse(gateway.isApplicationHidden("com.android.chrome"))
    }

    @Test
    fun `non-allowlisted vpn is hidden and allowlisted vpn stays visible`() {
        val gateway = FakeDevicePolicyGateway()
        val detector = FakeQuarantineDetector(vpns = setOf("com.some.vpn", "com.tailscale.ipn"))
        val reconciler = PolicyReconciler(gateway, detector)

        reconciler.reconcile(
            samplePolicy(hiddenPackages = emptyList()),
            now,
            false,
            installedPackages = setOf("com.outswitch", "com.some.vpn", "com.tailscale.ipn"),
            paired = true,
        )

        assertTrue(gateway.isApplicationHidden("com.some.vpn"))
        assertFalse(gateway.isApplicationHidden("com.tailscale.ipn"))
    }

    @Test
    fun `com_outswitch detected as browser and vpn is never hidden`() {
        val gateway = FakeDevicePolicyGateway()
        val detector = FakeQuarantineDetector(
            browsers = setOf("com.outswitch"),
            vpns = setOf("com.outswitch"),
        )
        val reconciler = PolicyReconciler(gateway, detector)

        reconciler.reconcile(
            samplePolicy(hiddenPackages = listOf("com.outswitch")),
            now,
            false,
            installedPackages = setOf("com.outswitch", "com.android.chrome"),
            paired = true,
        )

        assertFalse(gateway.isApplicationHidden("com.outswitch"))
    }

    @Test
    fun `package in hidden_packages stays hidden even when allowlisted as browser`() {
        val gateway = FakeDevicePolicyGateway()
        val detector = FakeQuarantineDetector(browsers = setOf("org.mozilla.firefox"))
        val reconciler = PolicyReconciler(gateway, detector)

        reconciler.reconcile(
            samplePolicy(
                hiddenPackages = listOf("org.mozilla.firefox"),
                allowedBrowsers = listOf("org.mozilla.firefox"),
            ),
            now,
            false,
            installedPackages = setOf("com.outswitch", "org.mozilla.firefox"),
            paired = true,
        )

        assertTrue(gateway.isApplicationHidden("org.mozilla.firefox"))
    }

    @Test
    fun `package that is both browser and vpn is hidden unless allowlisted as both`() {
        val gateway = FakeDevicePolicyGateway()
        val detector = FakeQuarantineDetector(
            browsers = setOf("com.hybrid.app"),
            vpns = setOf("com.hybrid.app"),
        )
        val reconciler = PolicyReconciler(gateway, detector)
        val installed = setOf("com.outswitch", "com.hybrid.app")

        reconciler.reconcile(
            samplePolicy(
                hiddenPackages = emptyList(),
                allowedBrowsers = listOf("com.hybrid.app"),
                allowedVpns = emptyList(),
            ),
            now,
            false,
            installed,
            paired = true,
        )
        assertTrue(gateway.isApplicationHidden("com.hybrid.app"))

        gateway.mutatorCalls.clear()
        reconciler.reconcile(
            samplePolicy(
                hiddenPackages = emptyList(),
                allowedBrowsers = listOf("com.hybrid.app"),
                allowedVpns = listOf("com.hybrid.app"),
            ),
            now,
            false,
            installed,
            paired = true,
        )
        assertFalse(gateway.isApplicationHidden("com.hybrid.app"))
    }

    @Test
    fun `adding a quarantined browser to allowed_browsers unhides it on the next reconcile`() {
        val gateway = FakeDevicePolicyGateway()
        val detector = FakeQuarantineDetector(browsers = setOf("org.mozilla.firefox"))
        val reconciler = PolicyReconciler(gateway, detector)
        val installed = setOf("com.outswitch", "com.android.chrome", "org.mozilla.firefox")

        reconciler.reconcile(
            samplePolicy(hiddenPackages = emptyList()),
            now,
            false,
            installed,
            paired = true,
        )
        assertTrue(gateway.isApplicationHidden("org.mozilla.firefox"))

        gateway.mutatorCalls.clear()
        reconciler.reconcile(
            samplePolicy(
                hiddenPackages = emptyList(),
                allowedBrowsers = listOf("com.android.chrome", "org.mozilla.firefox"),
            ),
            now,
            false,
            installed,
            paired = true,
        )
        assertFalse(gateway.isApplicationHidden("org.mozilla.firefox"))
        assertEquals(listOf("setApplicationHidden:org.mozilla.firefox:false"), gateway.mutatorCalls)
    }

    @Test
    fun `unpaired or paired without policy performs no quarantine mutations`() {
        val gateway = FakeDevicePolicyGateway()
        val detector = FakeQuarantineDetector(
            browsers = setOf("org.mozilla.firefox"),
            vpns = setOf("com.some.vpn"),
        )
        val reconciler = PolicyReconciler(gateway, detector)
        val installed = setOf("com.outswitch", "org.mozilla.firefox", "com.some.vpn")

        reconciler.reconcile(
            samplePolicy(hiddenPackages = emptyList()),
            now,
            false,
            installed,
            paired = false,
        )
        assertFalse(gateway.mutatorCalls.any { it.startsWith("setApplicationHidden") })

        reconciler.reconcile(null, now, false, installed, paired = true)
        assertFalse(gateway.mutatorCalls.any { it.startsWith("setApplicationHidden") })
        assertFalse(gateway.isApplicationHidden("org.mozilla.firefox"))
        assertFalse(gateway.isApplicationHidden("com.some.vpn"))
    }

    @Test
    fun `second reconcile with quarantine active makes zero mutator calls`() {
        val gateway = FakeDevicePolicyGateway()
        val detector = FakeQuarantineDetector(
            browsers = setOf("org.mozilla.firefox"),
            vpns = setOf("com.some.vpn"),
        )
        val reconciler = PolicyReconciler(gateway, detector)
        val installed = setOf(
            "com.outswitch",
            "com.android.chrome",
            "org.mozilla.firefox",
            "com.some.vpn",
        )

        reconciler.reconcile(samplePolicy(hiddenPackages = emptyList()), now, false, installed, paired = true)
        assertTrue(gateway.isApplicationHidden("org.mozilla.firefox"))
        assertTrue(gateway.isApplicationHidden("com.some.vpn"))

        gateway.mutatorCalls.clear()
        reconciler.reconcile(samplePolicy(hiddenPackages = emptyList()), now, false, installed, paired = true)
        assertEquals(emptyList<String>(), gateway.mutatorCalls)
    }

    @Test
    fun `detected package missing from installed inventory is still considered`() {
        val gateway = FakeDevicePolicyGateway()
        val detector = FakeQuarantineDetector(browsers = setOf("org.mozilla.firefox"))
        val reconciler = PolicyReconciler(gateway, detector)

        reconciler.reconcile(
            samplePolicy(hiddenPackages = emptyList()),
            now,
            false,
            installedPackages = setOf("com.outswitch", "com.android.chrome"),
            paired = true,
        )

        assertTrue(gateway.isApplicationHidden("org.mozilla.firefox"))
    }

    @Test
    fun `not alive with both modules suspends both installed guarded apps`() {
        val gateway = FakeDevicePolicyGateway()
        val reconciler = PolicyReconciler(gateway, FakeQuarantineDetector())
        val installed = setOf(
            "com.outswitch",
            "com.android.chrome",
            "com.instagram.android",
            "com.google.android.youtube",
        )
        val policy = samplePolicy(
            hiddenPackages = emptyList(),
            accessibilityModules = listOf("instagram_reels", "youtube_shorts"),
        )

        reconciler.reconcile(
            activePolicy = policy,
            now = now,
            isAccessibilityAlive = false,
            installedPackages = installed,
            paired = true,
        )

        assertTrue(gateway.isPackageSuspended("com.instagram.android"))
        assertTrue(gateway.isPackageSuspended("com.google.android.youtube"))
        assertFalse(gateway.isPackageSuspended("com.outswitch"))
    }

    @Test
    fun `alive suspends nothing and unsuspends previously suspended guarded apps`() {
        val gateway = FakeDevicePolicyGateway()
        val reconciler = PolicyReconciler(gateway, FakeQuarantineDetector())
        val installed = setOf(
            "com.outswitch",
            "com.android.chrome",
            "com.instagram.android",
            "com.google.android.youtube",
        )
        val policy = samplePolicy(
            hiddenPackages = emptyList(),
            accessibilityModules = listOf("instagram_reels", "youtube_shorts"),
        )

        reconciler.reconcile(policy, now, isAccessibilityAlive = false, installedPackages = installed, paired = true)
        assertTrue(gateway.isPackageSuspended("com.instagram.android"))
        assertTrue(gateway.isPackageSuspended("com.google.android.youtube"))

        gateway.mutatorCalls.clear()
        reconciler.reconcile(policy, now, isAccessibilityAlive = true, installedPackages = installed, paired = true)

        assertFalse(gateway.isPackageSuspended("com.instagram.android"))
        assertFalse(gateway.isPackageSuspended("com.google.android.youtube"))
        assertEquals(
            setOf(
                "setPackagesSuspended:com.instagram.android:false",
                "setPackagesSuspended:com.google.android.youtube:false",
            ),
            gateway.mutatorCalls.toSet(),
        )
    }

    @Test
    fun `removing a module unsuspends its app while accessibility is dead`() {
        val gateway = FakeDevicePolicyGateway()
        val reconciler = PolicyReconciler(gateway, FakeQuarantineDetector())
        val installed = setOf(
            "com.outswitch",
            "com.android.chrome",
            "com.instagram.android",
            "com.google.android.youtube",
        )

        reconciler.reconcile(
            samplePolicy(
                hiddenPackages = emptyList(),
                accessibilityModules = listOf("instagram_reels", "youtube_shorts"),
            ),
            now,
            isAccessibilityAlive = false,
            installedPackages = installed,
            paired = true,
        )
        assertTrue(gateway.isPackageSuspended("com.instagram.android"))
        assertTrue(gateway.isPackageSuspended("com.google.android.youtube"))

        gateway.mutatorCalls.clear()
        reconciler.reconcile(
            samplePolicy(
                hiddenPackages = emptyList(),
                accessibilityModules = listOf("instagram_reels"),
            ),
            now,
            isAccessibilityAlive = false,
            installedPackages = installed,
            paired = true,
        )

        assertTrue(gateway.isPackageSuspended("com.instagram.android"))
        assertFalse(gateway.isPackageSuspended("com.google.android.youtube"))
        assertEquals(listOf("setPackagesSuspended:com.google.android.youtube:false"), gateway.mutatorCalls)
    }

    @Test
    fun `empty accessibility_modules suspends nothing`() {
        val gateway = FakeDevicePolicyGateway()
        val reconciler = PolicyReconciler(gateway, FakeQuarantineDetector())
        val installed = setOf(
            "com.outswitch",
            "com.android.chrome",
            "com.instagram.android",
            "com.google.android.youtube",
        )

        reconciler.reconcile(
            samplePolicy(hiddenPackages = emptyList(), accessibilityModules = emptyList()),
            now,
            isAccessibilityAlive = false,
            installedPackages = installed,
            paired = true,
        )

        assertFalse(gateway.isPackageSuspended("com.instagram.android"))
        assertFalse(gateway.isPackageSuspended("com.google.android.youtube"))
        assertFalse(gateway.mutatorCalls.any { it.startsWith("setPackagesSuspended:") })
    }

    @Test
    fun `guarded app not installed is untouched`() {
        val gateway = FakeDevicePolicyGateway()
        val reconciler = PolicyReconciler(gateway, FakeQuarantineDetector())
        val installed = setOf(
            "com.outswitch",
            "com.android.chrome",
            "com.instagram.android",
        )
        val policy = samplePolicy(
            hiddenPackages = emptyList(),
            accessibilityModules = listOf("instagram_reels", "youtube_shorts"),
        )

        reconciler.reconcile(
            activePolicy = policy,
            now = now,
            isAccessibilityAlive = false,
            installedPackages = installed,
            paired = true,
        )

        assertTrue(gateway.isPackageSuspended("com.instagram.android"))
        assertFalse(gateway.isPackageSuspended("com.google.android.youtube"))
        assertFalse(gateway.mutatorCalls.any { it.contains("com.google.android.youtube") })
    }

    @Test
    fun `unpaired or no policy makes zero suspend calls`() {
        val gateway = FakeDevicePolicyGateway()
        val reconciler = PolicyReconciler(gateway, FakeQuarantineDetector())
        val installed = setOf(
            "com.outswitch",
            "com.android.chrome",
            "com.instagram.android",
            "com.google.android.youtube",
        )

        reconciler.reconcile(
            activePolicy = samplePolicy(
                hiddenPackages = emptyList(),
                accessibilityModules = listOf("instagram_reels", "youtube_shorts"),
            ),
            now = now,
            isAccessibilityAlive = false,
            installedPackages = installed,
            paired = false,
        )
        assertFalse(gateway.mutatorCalls.any { it.startsWith("setPackagesSuspended:") })

        gateway.mutatorCalls.clear()
        reconciler.reconcile(
            activePolicy = null,
            now = now,
            isAccessibilityAlive = false,
            installedPackages = installed,
            paired = true,
        )
        assertFalse(gateway.mutatorCalls.any { it.startsWith("setPackagesSuspended:") })
    }

    @Test
    fun `repeated reconcile with unchanged penalty state makes zero mutator calls`() {
        val gateway = FakeDevicePolicyGateway()
        val reconciler = PolicyReconciler(gateway, FakeQuarantineDetector())
        val installed = setOf(
            "com.outswitch",
            "com.android.chrome",
            "com.instagram.android",
            "com.google.android.youtube",
        )
        val policy = samplePolicy(
            hiddenPackages = emptyList(),
            accessibilityModules = listOf("instagram_reels", "youtube_shorts"),
        )

        reconciler.reconcile(policy, now, isAccessibilityAlive = false, installedPackages = installed, paired = true)
        assertTrue(gateway.mutatorCalls.isNotEmpty())

        gateway.mutatorCalls.clear()
        reconciler.reconcile(policy, now, isAccessibilityAlive = false, installedPackages = installed, paired = true)
        assertEquals(emptyList<String>(), gateway.mutatorCalls)
    }

    private class FakeQuarantineDetector(
        private val browsers: Set<String> = emptySet(),
        private val vpns: Set<String> = emptySet(),
    ) : QuarantineDetector {
        override fun browsers(): Set<String> = browsers

        override fun vpns(): Set<String> = vpns
    }

    private class FakeDevicePolicyGateway : DevicePolicyGateway {
        private val uninstallBlocked = mutableSetOf<String>()
        private var userControlDisabledPackages: List<String> = emptyList()
        private var autoTimeEnabled = false
        private var autoTimeZoneEnabled = false
        private val userRestrictions = mutableSetOf<String>()
        private var privateDnsHost: String? = null
        private val hiddenPackages = mutableSetOf<String>()
        private val suspendedPackages = mutableSetOf<String>()
        private val appRestrictions = mutableMapOf<String, ChromeRestrictions>()

        val mutatorCalls = mutableListOf<String>()

        override fun isDeviceOwnerApp(): Boolean = true

        override fun isUninstallBlocked(packageName: String): Boolean = packageName in uninstallBlocked

        override fun setUninstallBlocked(packageName: String, uninstallBlocked: Boolean) {
            mutatorCalls += "setUninstallBlocked:$packageName:$uninstallBlocked"
            if (uninstallBlocked) this.uninstallBlocked += packageName else this.uninstallBlocked -= packageName
        }

        override fun getUserControlDisabledPackages(): List<String> = userControlDisabledPackages

        override fun setUserControlDisabledPackages(packages: List<String>) {
            mutatorCalls += "setUserControlDisabledPackages:${packages.joinToString(",")}"
            userControlDisabledPackages = packages.toList()
        }

        override fun getAutoTimeEnabled(): Boolean = autoTimeEnabled

        override fun setAutoTimeEnabled(enabled: Boolean) {
            mutatorCalls += "setAutoTimeEnabled:$enabled"
            autoTimeEnabled = enabled
        }

        override fun getAutoTimeZoneEnabled(): Boolean = autoTimeZoneEnabled

        override fun setAutoTimeZoneEnabled(enabled: Boolean) {
            mutatorCalls += "setAutoTimeZoneEnabled:$enabled"
            autoTimeZoneEnabled = enabled
        }

        override fun getUserRestrictions(): Set<String> = userRestrictions.toSet()

        override fun addUserRestriction(restriction: String) {
            mutatorCalls += "addUserRestriction:$restriction"
            userRestrictions += restriction
        }

        override fun clearUserRestriction(restriction: String) {
            mutatorCalls += "clearUserRestriction:$restriction"
            userRestrictions -= restriction
        }

        override fun getGlobalPrivateDnsHost(): String? = privateDnsHost

        override fun setGlobalPrivateDnsModeSpecifiedHost(host: String): Int {
            mutatorCalls += "setGlobalPrivateDnsModeSpecifiedHost:$host"
            privateDnsHost = host
            return 0
        }

        override fun isApplicationHidden(packageName: String): Boolean = packageName in hiddenPackages

        override fun setApplicationHidden(packageName: String, hidden: Boolean): Boolean {
            mutatorCalls += "setApplicationHidden:$packageName:$hidden"
            if (hidden) hiddenPackages += packageName else hiddenPackages -= packageName
            return true
        }

        override fun isPackageSuspended(packageName: String): Boolean = packageName in suspendedPackages

        override fun setPackagesSuspended(packageNames: List<String>, suspended: Boolean): List<String> {
            for (pkg in packageNames) {
                mutatorCalls += "setPackagesSuspended:$pkg:$suspended"
                if (suspended) suspendedPackages += pkg else suspendedPackages -= pkg
            }
            return emptyList()
        }

        override fun getApplicationRestrictions(packageName: String): ChromeRestrictions? = appRestrictions[packageName]

        override fun setApplicationRestrictions(packageName: String, restrictions: ChromeRestrictions) {
            mutatorCalls += "setApplicationRestrictions:$packageName"
            appRestrictions[packageName] = restrictions
        }
    }
}
