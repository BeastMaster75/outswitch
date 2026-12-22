package com.outswitch.sync

import android.app.admin.DevicePolicyManager
import com.google.crypto.tink.subtle.Ed25519Sign
import com.outswitch.crypto.Hashing
import com.outswitch.crypto.RequestSignature
import com.outswitch.crypto.TestVectors
import com.outswitch.policy.ChromeRestrictions
import com.outswitch.policy.DevicePolicyGateway
import com.outswitch.policy.QuarantineDetector
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Base64

internal object SyncTestFixtures {
    fun keyASeed(): ByteArray {
        val hex = TestVectors.load()
            .getValue("ed25519").jsonObject
            .getValue("key_a").jsonObject
            .getValue("seed_hex").jsonPrimitive.content
        return TestVectors.hexToBytes(hex)
    }

    fun keyAPubB64(): String = TestVectors.load()
        .getValue("ed25519").jsonObject
        .getValue("key_a").jsonObject
        .getValue("public_key_b64").jsonPrimitive.content

    fun keyBSeed(): ByteArray {
        val hex = TestVectors.load()
            .getValue("ed25519").jsonObject
            .getValue("key_b").jsonObject
            .getValue("seed_hex").jsonPrimitive.content
        return TestVectors.hexToBytes(hex)
    }

    fun keyBPubB64(): String = TestVectors.load()
        .getValue("ed25519").jsonObject
        .getValue("key_b").jsonObject
        .getValue("public_key_b64").jsonPrimitive.content

    fun exampleConfigJson(): String {
        val cases = TestVectors.load().getValue("canonical_json").jsonArray
        val entry = cases.first {
            it.jsonObject.getValue("name").jsonPrimitive.content == "example_config"
        }.jsonObject
        return entry.getValue("canonical_json").jsonPrimitive.content
    }

    fun exampleConfigHash(): String {
        val cases = TestVectors.load().getValue("canonical_json").jsonArray
        val entry = cases.first {
            it.jsonObject.getValue("name").jsonPrimitive.content == "example_config"
        }.jsonObject
        return entry.getValue("policy_hash").jsonPrimitive.content
    }

    fun signRequest(
        seed: ByteArray,
        method: String,
        path: String,
        timestamp: String,
        nonce: String,
        body: ByteArray,
    ): String {
        val msg = RequestSignature.buildSignedMessage(method, path, timestamp, nonce, body)
        val sig = Ed25519Sign(seed).sign(msg.toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(sig)
    }
}

internal class RecordingDevicePolicyGateway(
    var deviceOwner: Boolean = true,
    var onAnyMutator: (() -> Unit)? = null,
    val dpmInstalledPackages: MutableSet<String>? = null,
) : DevicePolicyGateway {
    private val uninstallBlocked = mutableSetOf<String>()
    private var userControlDisabled = emptyList<String>()
    private var autoTime = false
    private var autoTimeZone = false
    private val restrictions = mutableSetOf<String>()
    var dnsHostState: String? = null
    var dnsResult = DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR
    val hiddenPackageSet = mutableSetOf<String>()
    val suspendedPackageSet = mutableSetOf<String>()
    private val appRestrictions = mutableMapOf<String, ChromeRestrictions>()
    val mutatorCalls = mutableListOf<String>()

    override fun isDeviceOwnerApp(): Boolean = deviceOwner

    override fun isUninstallBlocked(packageName: String): Boolean = packageName in uninstallBlocked

    override fun setUninstallBlocked(packageName: String, uninstallBlocked: Boolean) {
        onAnyMutator?.invoke()
        mutatorCalls += "setUninstallBlocked:$packageName:$uninstallBlocked"
        if (uninstallBlocked) this.uninstallBlocked += packageName else this.uninstallBlocked -= packageName
    }

    override fun getUserControlDisabledPackages(): List<String> = userControlDisabled

    override fun setUserControlDisabledPackages(packages: List<String>) {
        onAnyMutator?.invoke()
        mutatorCalls += "setUserControlDisabledPackages:${packages.joinToString(",")}"
        userControlDisabled = packages.toList()
    }

    override fun getAutoTimeEnabled(): Boolean = autoTime

    override fun setAutoTimeEnabled(enabled: Boolean) {
        onAnyMutator?.invoke()
        mutatorCalls += "setAutoTimeEnabled:$enabled"
        autoTime = enabled
    }

    override fun getAutoTimeZoneEnabled(): Boolean = autoTimeZone

    override fun setAutoTimeZoneEnabled(enabled: Boolean) {
        onAnyMutator?.invoke()
        mutatorCalls += "setAutoTimeZoneEnabled:$enabled"
        autoTimeZone = enabled
    }

    override fun getUserRestrictions(): Set<String> = restrictions.toSet()

    override fun addUserRestriction(restriction: String) {
        onAnyMutator?.invoke()
        mutatorCalls += "addUserRestriction:$restriction"
        restrictions += restriction
    }

    override fun clearUserRestriction(restriction: String) {
        onAnyMutator?.invoke()
        mutatorCalls += "clearUserRestriction:$restriction"
        restrictions -= restriction
    }

    override fun getGlobalPrivateDnsHost(): String? = dnsHostState

    override fun setGlobalPrivateDnsModeSpecifiedHost(host: String): Int {
        onAnyMutator?.invoke()
        mutatorCalls += "setGlobalPrivateDnsModeSpecifiedHost:$host"
        if (dnsResult == DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR) dnsHostState = host
        return dnsResult
    }

    override fun isApplicationHidden(packageName: String): Boolean = packageName in hiddenPackageSet

    override fun setApplicationHidden(packageName: String, hidden: Boolean): Boolean {
        onAnyMutator?.invoke()
        mutatorCalls += "setApplicationHidden:$packageName:$hidden"
        if (dpmInstalledPackages != null && packageName !in dpmInstalledPackages) {
            return false
        }
        if (hidden) hiddenPackageSet += packageName else hiddenPackageSet -= packageName
        return true
    }

    override fun isPackageSuspended(packageName: String): Boolean = packageName in suspendedPackageSet

    override fun setPackagesSuspended(packageNames: List<String>, suspended: Boolean): List<String> {
        val failed = mutableListOf<String>()
        for (pkg in packageNames) {
            onAnyMutator?.invoke()
            mutatorCalls += "setPackagesSuspended:$pkg:$suspended"
            if (dpmInstalledPackages != null && pkg !in dpmInstalledPackages) {
                failed += pkg
            } else if (suspended) {
                suspendedPackageSet += pkg
            } else {
                suspendedPackageSet -= pkg
            }
        }
        return failed
    }

    override fun getApplicationRestrictions(packageName: String): ChromeRestrictions? = appRestrictions[packageName]

    override fun setApplicationRestrictions(packageName: String, restrictions: ChromeRestrictions) {
        onAnyMutator?.invoke()
        mutatorCalls += "setApplicationRestrictions:$packageName"
        appRestrictions[packageName] = restrictions
    }
}

internal class FakeQuarantineDetector(
    private val browsers: Set<String> = emptySet(),
    private val vpns: Set<String> = emptySet(),
) : QuarantineDetector {
    override fun browsers(): Set<String> = browsers

    override fun vpns(): Set<String> = vpns
}
