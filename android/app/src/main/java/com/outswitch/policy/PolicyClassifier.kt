package com.outswitch.policy

import java.util.BitSet

enum class DiffClassification {
    NOOP,
    TIGHTEN_ONLY,
    LOOSEN_REQUIRED,
}

data class PolicyDiffResult(
    val classification: DiffClassification,
    val weakenedFields: List<String>,
)

/**
 * Classifies a proposed policy against the active policy according to docs/protocol.md §5.1.
 * Evaluates effective weekly schedules across all 10,080 minutes with bounded BitSet buffers.
 */
object PolicyClassifier {
    private const val MINUTES_PER_DAY = 1440
    private const val MINUTES_PER_WEEK = 7 * MINUTES_PER_DAY

    fun classify(active: Policy?, proposed: Policy): PolicyDiffResult {
        if (active == null) {
            return PolicyDiffResult(DiffClassification.TIGHTEN_ONLY, emptyList())
        }
        if (active == proposed) {
            return PolicyDiffResult(DiffClassification.NOOP, emptyList())
        }

        val weakened = sortedSetOf<String>()

        if (active.meta.schemaVersion != proposed.meta.schemaVersion) {
            weakened.add("meta.schema_version")
        }

        checkFriction(active.friction, proposed.friction, weakened)
        checkBaselineDirectFields(active.baseline, proposed.baseline, weakened)
        checkEffectiveWeeklyPolicy(active, proposed, weakened)

        return if (weakened.isEmpty()) {
            PolicyDiffResult(DiffClassification.TIGHTEN_ONLY, emptyList())
        } else {
            PolicyDiffResult(DiffClassification.LOOSEN_REQUIRED, weakened.toList())
        }
    }

    private fun checkFriction(
        active: FrictionConfig,
        proposed: FrictionConfig,
        weakened: MutableSet<String>,
    ) {
        if (proposed.typingWords < active.typingWords) weakened.add("friction.typing_words")
        if (proposed.minTypingSeconds < active.minTypingSeconds) weakened.add("friction.min_typing_seconds")
        if (proposed.cooldownMinutes < active.cooldownMinutes) weakened.add("friction.cooldown_minutes")
        if (proposed.claimWindowMinutes > active.claimWindowMinutes) weakened.add("friction.claim_window_minutes")
        if (proposed.breakGlassHours < active.breakGlassHours) weakened.add("friction.break_glass_hours")
        if (proposed.breakGlassClaimMinutes > active.breakGlassClaimMinutes) {
            weakened.add("friction.break_glass_claim_minutes")
        }
    }

    private fun checkBaselineDirectFields(
        active: BaselineConfig,
        proposed: BaselineConfig,
        weakened: MutableSet<String>,
    ) {
        if (active.privateDnsHost != proposed.privateDnsHost) {
            val allowed = PolicyValidator.ALLOWED_PRIVATE_DNS_HOSTS
            if (active.privateDnsHost !in allowed || proposed.privateDnsHost !in allowed) {
                weakened.add("baseline.private_dns_host")
            }
        }

        if (hasAddedItem(active.allowedBrowsers, proposed.allowedBrowsers)) {
            weakened.add("baseline.allowed_browsers")
        }
        if (hasAddedItem(active.allowedVpns, proposed.allowedVpns)) {
            weakened.add("baseline.allowed_vpns")
        }
        if (hasRemovedItem(active.accessibilityModules, proposed.accessibilityModules)) {
            weakened.add("baseline.accessibility_modules")
        }

        val oldChrome = active.chrome
        val newChrome = proposed.chrome
        if (oldChrome.forceGoogleSafeSearch && !newChrome.forceGoogleSafeSearch) {
            weakened.add("baseline.chrome.force_google_safe_search")
        }
        if (newChrome.forceYouTubeRestrict < oldChrome.forceYouTubeRestrict) {
            weakened.add("baseline.chrome.force_youtube_restrict")
        }
        if (
            oldChrome.incognitoModeAvailability != newChrome.incognitoModeAvailability &&
            (
                oldChrome.incognitoModeAvailability !in 0..2 ||
                    newChrome.incognitoModeAvailability !in 0..2 ||
                    newChrome.incognitoModeAvailability != 1
                )
        ) {
            weakened.add("baseline.chrome.incognito_mode_availability")
        }
        if (oldChrome.dnsOverHttpsMode != newChrome.dnsOverHttpsMode) {
            weakened.add("baseline.chrome.dns_over_https_mode")
        }
        // A policy stored before the cap may list more URLs than Chrome ever allowed.
        val oldAllowed = oldChrome.urlAllowlist.take(PolicyValidator.MAX_URL_ENTRIES)
        if (hasAddedItem(oldAllowed, newChrome.urlAllowlist)) {
            weakened.add("baseline.chrome.url_allowlist")
        }
    }

    private fun checkEffectiveWeeklyPolicy(
        active: Policy,
        proposed: Policy,
        weakened: MutableSet<String>,
    ) {
        val activeHidden = active.baseline.hiddenPackages.toSet()
        val proposedHidden = proposed.baseline.hiddenPackages.toSet()
        if (activeHidden.any { it !in proposedHidden }) {
            weakened.add("baseline.hidden_packages")
        }

        val activeUrls = active.baseline.chrome.urlBlocklist.toSet()
        val proposedUrls = proposed.baseline.chrome.urlBlocklist.toSet()
        val activeRestrictions = active.baseline.userRestrictions.toSet()
        val proposedRestrictions = proposed.baseline.userRestrictions.toSet()

        if (active.schedules.isEmpty() && proposed.schedules.isEmpty()) {
            if (activeUrls.any { it !in proposedUrls }) {
                weakened.add("baseline.chrome.url_blocklist")
            }
            if (activeRestrictions.any { it !in proposedRestrictions }) {
                weakened.add("baseline.user_restrictions")
            }
            return
        }

        val coverage = WeeklyCoverage(active.schedules, proposed.schedules)

        coverage.checkCoverageLosses(
            activeBaseline = activeHidden,
            proposedBaseline = proposedHidden,
            activeScheduleSets = active.schedules.map { it.suspendPackages.toSet() },
            proposedScheduleSets = proposed.schedules.map { it.suspendPackages.toSet() },
            baselineField = null,
            weakened = weakened,
        )
        coverage.checkCoverageLosses(
            activeBaseline = activeUrls,
            proposedBaseline = proposedUrls,
            activeScheduleSets = active.schedules.map { it.extraUrlBlocklist.toSet() },
            proposedScheduleSets = proposed.schedules.map { it.extraUrlBlocklist.toSet() },
            baselineField = "baseline.chrome.url_blocklist",
            weakened = weakened,
        )
        coverage.checkCoverageLosses(
            activeBaseline = activeRestrictions,
            proposedBaseline = proposedRestrictions,
            activeScheduleSets = active.schedules.map { it.extraRestrictions.toSet() },
            proposedScheduleSets = proposed.schedules.map { it.extraRestrictions.toSet() },
            baselineField = "baseline.user_restrictions",
            weakened = weakened,
        )
    }

    private class WeeklyCoverage(
        activeSchedules: List<ScheduleConfig>,
        proposedSchedules: List<ScheduleConfig>,
    ) {
        private val oldMasks = activeSchedules.map(::buildScheduleMask)
        private val newMasks = proposedSchedules.map(::buildScheduleMask)
        private val oldUnion = BitSet(MINUTES_PER_WEEK)
        private val newUnion = BitSet(MINUTES_PER_WEEK)

        fun checkCoverageLosses(
            activeBaseline: Set<String>,
            proposedBaseline: Set<String>,
            activeScheduleSets: List<Set<String>>,
            proposedScheduleSets: List<Set<String>>,
            baselineField: String?,
            weakened: MutableSet<String>,
        ) {
            if (baselineField != null && baselineField !in weakened) {
                for (item in activeBaseline) {
                    if (item in proposedBaseline) continue
                    fillUnion(proposedScheduleSets, newMasks, item, newUnion)
                    if (newUnion.nextClearBit(0) < MINUTES_PER_WEEK) {
                        weakened.add(baselineField)
                        break
                    }
                }
            }

            if ("schedules" in weakened || activeScheduleSets.isEmpty()) return
            val seenScheduled = HashSet<String>()
            for (items in activeScheduleSets) {
                for (item in items) {
                    if (!seenScheduled.add(item)) continue
                    if (item in activeBaseline || item in proposedBaseline) continue
                    fillUnion(activeScheduleSets, oldMasks, item, oldUnion)
                    fillUnion(proposedScheduleSets, newMasks, item, newUnion)
                    oldUnion.andNot(newUnion)
                    if (!oldUnion.isEmpty) {
                        weakened.add("schedules")
                        return
                    }
                }
            }
        }

        private fun fillUnion(
            scheduleSets: List<Set<String>>,
            scheduleMasks: List<BitSet>,
            item: String,
            target: BitSet,
        ) {
            target.clear()
            for (i in scheduleSets.indices) {
                if (item in scheduleSets[i]) {
                    target.or(scheduleMasks[i])
                }
            }
        }
    }

    private fun buildScheduleMask(schedule: ScheduleConfig): BitSet {
        val bits = BitSet(MINUTES_PER_WEEK)
        val startMin = PolicyValidator.parseScheduleMinutes(schedule.start, allow2400 = false)
            ?: throw IllegalArgumentException("Invalid schedule start time: ${schedule.start}")
        val endMin = PolicyValidator.parseScheduleMinutes(schedule.end, allow2400 = true)
            ?: throw IllegalArgumentException("Invalid schedule end time: ${schedule.end}")
        require(startMin != endMin) { "Schedule ${schedule.name} has empty window ${schedule.start}..${schedule.end}" }

        for (day in schedule.days) {
            val dayIdx = PolicyValidator.dayIndex(day)
                ?: throw IllegalArgumentException("Invalid schedule day: $day")
            val dayOffset = dayIdx * MINUTES_PER_DAY
            if (startMin < endMin) {
                bits.set(dayOffset + startMin, dayOffset + endMin)
            } else {
                bits.set(dayOffset + startMin, dayOffset + MINUTES_PER_DAY)
                if (endMin > 0) {
                    val nextDayOffset = ((dayIdx + 1) % 7) * MINUTES_PER_DAY
                    bits.set(nextDayOffset, nextDayOffset + endMin)
                }
            }
        }
        return bits
    }

    private fun hasAddedItem(oldList: List<String>, newList: List<String>): Boolean {
        val oldSet = oldList.toSet()
        return newList.any { it !in oldSet }
    }

    private fun hasRemovedItem(oldList: List<String>, newList: List<String>): Boolean {
        val newSet = newList.toSet()
        return oldList.any { it !in newSet }
    }
}
