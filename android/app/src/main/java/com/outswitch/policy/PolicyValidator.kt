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

    private val VALID_DAYS: Set<String> = setOf(
        "mon",
        "tue",
        "wed",
        "thu",
        "fri",
        "sat",
        "sun",
    )

    private val TIME_REGEX = Regex("""^([0-9]{2}):([0-9]{2})$""")

    fun parseAndValidate(rawJson: String): PolicyParseResult {
        val parsed = Policy.parse(rawJson)
        if (parsed !is PolicyParseResult.Valid) return parsed
        return when (val result = validate(parsed.policy)) {
            ValidationResult.Valid -> parsed
            is ValidationResult.Invalid -> PolicyParseResult.Invalid(result.error, result.field)
        }
    }

    fun validate(policy: Policy): ValidationResult {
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

        return ValidationResult.Valid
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
            if (day !in VALID_DAYS) {
                return ValidationResult.Invalid("invalid_value", "$prefix.days[$idx]")
            }
        }
        if (!isValidScheduleTime(schedule.start, allow2400 = false)) {
            return ValidationResult.Invalid("invalid_time_format", "$prefix.start")
        }
        if (!isValidScheduleTime(schedule.end, allow2400 = true)) {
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

    private fun isValidScheduleTime(value: String, allow2400: Boolean): Boolean {
        val match = TIME_REGEX.matchEntire(value) ?: return false
        val hour = match.groupValues[1].toInt()
        val minute = match.groupValues[2].toInt()
        if (allow2400 && hour == 24 && minute == 0) return true
        return hour in 0..23 && minute in 0..59
    }
}
