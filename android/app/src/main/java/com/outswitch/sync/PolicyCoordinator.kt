package com.outswitch.sync

import com.outswitch.crypto.CanonicalJson
import com.outswitch.dpm.PairedKeyStore
import com.outswitch.policy.DevicePolicyGateway
import com.outswitch.policy.DiffClassification
import com.outswitch.policy.InstalledPackagesProvider
import com.outswitch.policy.Policy
import com.outswitch.policy.PolicyClassifier
import com.outswitch.policy.PolicyDiffResult
import com.outswitch.policy.PolicyParseResult
import com.outswitch.policy.PolicyReconciler
import com.outswitch.policy.PolicyValidator
import com.outswitch.policy.QuarantineDetector
import java.time.Instant

sealed interface ApplyOutcome {
    data class Applied(val policyHash: String) : ApplyOutcome
    data class Invalid(val error: String, val field: String) : ApplyOutcome
}

sealed interface DiffOutcome {
    data class Classified(val result: PolicyDiffResult) : DiffOutcome
    data class Invalid(val error: String, val field: String) : DiffOutcome
}

data class StatusSnapshot(
    val schemaVersion: Int,
    val deviceOwner: Boolean,
    val policyHash: String,
    val privateDns: String,
    val hiddenCount: Int,
    val accessibilityAlive: Boolean,
)

/**
 * Serializes policy validation/persistence, reconciliation, and status snapshots so
 * concurrent HTTP requests or background triggers cannot observe or apply out-of-order state.
 */
class PolicyCoordinator(
    private val policyStore: PolicyStore,
    private val pairedKeyStore: PairedKeyStore,
    private val gateway: DevicePolicyGateway,
    private val installedPackagesProvider: InstalledPackagesProvider,
    private val accessibilityLiveness: () -> Boolean,
    private val accessibilityServiceShipped: () -> Boolean,
    quarantineDetector: QuarantineDetector,
    private val nowClock: () -> Instant = { Instant.now() },
) {
    private val lock = Any()
    private val reconciler = PolicyReconciler(gateway, quarantineDetector)

    fun applyPolicy(rawJson: String): ApplyOutcome {
        val parsed = PolicyValidator.parseAndValidate(rawJson)
        if (parsed !is PolicyParseResult.Valid) {
            val invalid = parsed as PolicyParseResult.Invalid
            return ApplyOutcome.Invalid(invalid.error, invalid.field)
        }
        val canonicalJson = CanonicalJson.canonicalize(rawJson)

        synchronized(lock) {
            val previousPolicy = policyStore.load()?.policy
            val previousTracked = policyStore.loadTrackedHiddenTargets()
            val explicitTargets = buildExplicitTargets(parsed.policy, previousPolicy, previousTracked)
            policyStore.saveTrackedHiddenTargets(explicitTargets)

            val policyHash = policyStore.saveCanonical(canonicalJson)
            reconcileLocked(parsed.policy, explicitTargets)
            persistCurrentlyHiddenTargets(explicitTargets)
            return ApplyOutcome.Applied(policyHash)
        }
    }

    fun diffPolicy(rawJson: String): DiffOutcome {
        val parsed = PolicyValidator.parseAndValidate(rawJson)
        if (parsed !is PolicyParseResult.Valid) {
            val invalid = parsed as PolicyParseResult.Invalid
            return DiffOutcome.Invalid(invalid.error, invalid.field)
        }

        val activePolicy = synchronized(lock) {
            val stored = policyStore.load()
            if (stored == null && policyStore.hasStoredPolicy()) {
                // Nothing to compare with, so the proposal cannot be shown to be as strict.
                return DiffOutcome.Classified(PolicyDiffResult(DiffClassification.LOOSEN_REQUIRED, emptyList()))
            }
            stored?.policy
        }
        return DiffOutcome.Classified(PolicyClassifier.classify(activePolicy, parsed.policy))
    }

    /** Returns `false` when Private DNS could not be set and the run is worth retrying. */
    fun reconcileCurrent(): Boolean {
        synchronized(lock) {
            if (!gateway.isDeviceOwnerApp()) return true
            val stored = policyStore.load()
            val tracked = policyStore.loadTrackedHiddenTargets()
            val explicitTargets = buildExplicitTargets(stored?.policy, null, tracked)
            val dnsApplied = reconcileLocked(stored?.policy, explicitTargets)
            persistCurrentlyHiddenTargets(explicitTargets)
            return dnsApplied
        }
    }

    fun readStatus(): StatusSnapshot {
        synchronized(lock) {
            val stored = policyStore.load()
            val isDeviceOwner = gateway.isDeviceOwnerApp()
            val privateDns = if (isDeviceOwner) gateway.getGlobalPrivateDnsHost().orEmpty() else ""
            val hiddenCount = if (isDeviceOwner) {
                val visible = installedPackagesProvider.getInstalledPackages()
                val explicitTargets = buildExplicitTargets(
                    current = stored?.policy,
                    previous = null,
                    tracked = policyStore.loadTrackedHiddenTargets(),
                )
                (visible + explicitTargets).count { gateway.isApplicationHidden(it) }
            } else {
                0
            }
            return StatusSnapshot(
                schemaVersion = stored?.policy?.meta?.schemaVersion ?: DEFAULT_SCHEMA_VERSION,
                deviceOwner = isDeviceOwner,
                policyHash = stored?.policyHash.orEmpty(),
                privateDns = privateDns,
                hiddenCount = hiddenCount,
                accessibilityAlive = accessibilityLiveness(),
            )
        }
    }

    private fun reconcileLocked(activePolicy: Policy?, explicitTargets: Set<String>): Boolean {
        val visible = installedPackagesProvider.getInstalledPackages()
        val effectivePackages = visible + explicitTargets
        return reconciler.reconcile(
            activePolicy = activePolicy,
            now = nowClock(),
            // An APK without the service could never lift the penalty, so it does not apply one.
            isAccessibilityAlive = !accessibilityServiceShipped() || accessibilityLiveness(),
            installedPackages = effectivePackages,
            paired = pairedKeyStore.isPaired(),
        )
    }

    private fun persistCurrentlyHiddenTargets(candidates: Set<String>) {
        if (!gateway.isDeviceOwnerApp()) return
        val stillHidden = candidates.filterTo(mutableSetOf()) { gateway.isApplicationHidden(it) }
        policyStore.saveTrackedHiddenTargets(stillHidden)
    }

    private fun buildExplicitTargets(
        current: Policy?,
        previous: Policy?,
        tracked: Set<String>,
    ): Set<String> = buildSet {
        current?.baseline?.hiddenPackages?.let(::addAll)
        previous?.baseline?.hiddenPackages?.let(::addAll)
        addAll(tracked)
    }

    private companion object {
        const val DEFAULT_SCHEMA_VERSION = 1
    }
}
