package com.outswitch.policy

import android.os.UserManager

sealed interface ValidationResult {
    data object Valid : ValidationResult
    data class Invalid(val error: String, val field: String) : ValidationResult
}

object PolicyValidator {
    val ALLOWED_PRIVATE_DNS_HOSTS: Set<String> = setOf(
        "family.adguard-dns.com",
        "family-filter-dns.cleanbrowsing.org",
    )

    /** Chrome applies only this many entries of a URL list and ignores the rest. */
    internal const val MAX_URL_ENTRIES = 1000

    private val DAY_INDEX: Map<String, Int> = mapOf(
        "mon" to 0,
        "tue" to 1,
        "wed" to 2,
        "thu" to 3,
        "fri" to 4,
        "sat" to 5,
        "sun" to 6,
    )

    private val TIME_REGEX = Regex("""^([0-9]{2}):([0-9]{2})$""")

    internal fun dayIndex(day: String): Int? = DAY_INDEX[day]

    internal fun parseScheduleMinutes(value: String, allow2400: Boolean): Int? {
        val match = TIME_REGEX.matchEntire(value) ?: return null
        val hour = match.groupValues[1].toInt()
        val minute = match.groupValues[2].toInt()
        if (allow2400 && hour == 24 && minute == 0) return 24 * 60
        if (hour !in 0..23 || minute !in 0..59) return null
        return hour * 60 + minute
    }

    /** Pass [capUrlLists] = false only for the stored policy, so a policy saved before the cap stays enforced. */
    fun parseAndValidate(rawJson: String, capUrlLists: Boolean = true): PolicyParseResult {
        val parsed = Policy.parse(rawJson)
        if (parsed !is PolicyParseResult.Valid) return parsed
        return when (val result = validate(parsed.policy, capUrlLists)) {
            ValidationResult.Valid -> parsed
            is ValidationResult.Invalid -> PolicyParseResult.Invalid(result.error, result.field)
        }
    }

    fun validate(policy: Policy, capUrlLists: Boolean = true): ValidationResult {
        if (policy.meta.schemaVersion != 1) {
            return ValidationResult.Invalid("unsupported_schema_version", "meta.schema_version")
        }

        validateFriction(policy.friction)?.let { return it }

        if (policy.baseline.privateDnsHost !in ALLOWED_PRIVATE_DNS_HOSTS) {
            return ValidationResult.Invalid("invalid_value", "baseline.private_dns_host")
        }

        validateRestrictions(policy.baseline.userRestrictions, "baseline.user_restrictions")?.let { return it }
        validateChrome(policy.baseline.chrome)?.let { return it }

        policy.schedules.forEachIndexed { index, schedule ->
            validateSchedule(schedule, "schedules[$index]")?.let { return it }
        }

        if (capUrlLists) validateUrlListSizes(policy)?.let { return it }

        return ValidationResult.Valid
    }

    private fun validateUrlListSizes(policy: Policy): ValidationResult.Invalid? {
        val chrome = policy.baseline.chrome
        if (chrome.urlAllowlist.size > MAX_URL_ENTRIES) {
            return ValidationResult.Invalid("too_many_entries", "baseline.chrome.url_allowlist")
        }
        var blocked = chrome.urlBlocklist.size
        if (blocked > MAX_URL_ENTRIES) {
            return ValidationResult.Invalid("too_many_entries", "baseline.chrome.url_blocklist")
        }
        // Every schedule counts, even if some never overlap: simpler, and it can only refuse too much.
        policy.schedules.forEachIndexed { index, schedule ->
            blocked += schedule.extraUrlBlocklist.size
            if (blocked > MAX_URL_ENTRIES) {
                return ValidationResult.Invalid("too_many_entries", "schedules[$index].extra_url_blocklist")
            }
        }
        return null
    }

    private fun validateFriction(friction: FrictionConfig): ValidationResult.Invalid? {
        val checks = listOf(
            Triple(friction.typingWords, 20..300, "friction.typing_words"),
            Triple(friction.minTypingSeconds, 10..300, "friction.min_typing_seconds"),
            Triple(friction.cooldownMinutes, 5..1440, "friction.cooldown_minutes"),
            Triple(friction.claimWindowMinutes, 5..60, "friction.claim_window_minutes"),
            Triple(friction.breakGlassHours, 24..168, "friction.break_glass_hours"),
            Triple(friction.breakGlassClaimMinutes, 30..240, "friction.break_glass_claim_minutes"),
        )
        for ((value, range, field) in checks) {
            if (value !in range) {
                return ValidationResult.Invalid("out_of_range", field)
            }
        }
        return null
    }

    private fun validateChrome(chrome: ChromeConfig): ValidationResult.Invalid? {
        if (chrome.forceYouTubeRestrict !in 0..2) {
            return ValidationResult.Invalid("out_of_range", "baseline.chrome.force_youtube_restrict")
        }
        if (chrome.incognitoModeAvailability !in 0..2) {
            return ValidationResult.Invalid("out_of_range", "baseline.chrome.incognito_mode_availability")
        }
        if (chrome.dnsOverHttpsMode != "off") {
            return ValidationResult.Invalid("invalid_value", "baseline.chrome.dns_over_https_mode")
        }
        return null
    }

    private fun validateSchedule(schedule: ScheduleConfig, prefix: String): ValidationResult.Invalid? {
        schedule.days.forEachIndexed { idx, day ->
            if (dayIndex(day) == null) {
                return ValidationResult.Invalid("invalid_value", "$prefix.days[$idx]")
            }
        }
        if (parseScheduleMinutes(schedule.start, allow2400 = false) == null) {
            return ValidationResult.Invalid("invalid_time_format", "$prefix.start")
        }
        if (parseScheduleMinutes(schedule.end, allow2400 = true) == null) {
            return ValidationResult.Invalid("invalid_time_format", "$prefix.end")
        }
        if (schedule.start == schedule.end) {
            return ValidationResult.Invalid("empty_schedule_window", "$prefix.end")
        }
        validateRestrictions(schedule.extraRestrictions, "$prefix.extra_restrictions")?.let { return it }
        return null
    }

    private fun validateRestrictions(restrictions: List<String>, fieldPrefix: String): ValidationResult.Invalid? {
        restrictions.forEachIndexed { idx, value ->
            val field = "$fieldPrefix[$idx]"
            if (value == UserManager.DISALLOW_CONFIG_VPN) {
                return ValidationResult.Invalid("vpn_restriction_forbidden", field)
            }
            if (value in RestrictionFloor.RESTRICTION_FLOOR) {
                return ValidationResult.Invalid("floor_restriction_forbidden", field)
            }
            if (value !in RestrictionFloor.KNOWN_RESTRICTIONS) {
                return ValidationResult.Invalid("unknown_restriction", field)
            }
        }
        return null
    }

}
