package com.outswitch.policy

import android.os.UserManager
import com.outswitch.crypto.TestVectors
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PolicyValidatorTest {
    private fun validPolicy(): Policy = Policy(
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
            privateDnsHost = "family.adguard-dns.com",
            allowedBrowsers = listOf("com.android.chrome"),
            allowedVpns = listOf("com.tailscale.ipn"),
            hiddenPackages = listOf("com.zhiliaoapp.musically"),
            userRestrictions = listOf(UserManager.DISALLOW_CONFIG_TETHERING),
            accessibilityModules = listOf("instagram_reels", "youtube_shorts"),
            chrome = ChromeConfig(
                forceGoogleSafeSearch = true,
                forceYouTubeRestrict = 2,
                incognitoModeAvailability = 1,
                dnsOverHttpsMode = "off",
                urlBlocklist = listOf("tiktok.com", "youtube.com/shorts"),
                urlAllowlist = emptyList(),
            ),
        ),
        schedules = listOf(
            ScheduleConfig(
                name = "deep_work",
                days = listOf("mon", "tue", "wed", "thu", "fri"),
                start = "09:00",
                end = "17:00",
                suspendPackages = listOf("com.instagram.android"),
                extraUrlBlocklist = listOf("*?tbm=isch"),
                extraRestrictions = emptyList(),
            ),
        ),
    )

    private fun exampleConfigJson(): String {
        val cases = TestVectors.load().getValue("canonical_json").jsonArray
        val entry = cases.first { it.jsonObject.getValue("name").jsonPrimitive.content == "example_config" }.jsonObject
        return entry.getValue("canonical_json").jsonPrimitive.content
    }

    private fun assertValid(policy: Policy) {
        assertEquals(ValidationResult.Valid, PolicyValidator.validate(policy))
    }

    private fun assertInvalid(policy: Policy, expectedField: String): ValidationResult.Invalid {
        val result = PolicyValidator.validate(policy)
        assertTrue("Expected Invalid for $expectedField, got $result", result is ValidationResult.Invalid)
        val invalid = result as ValidationResult.Invalid
        assertEquals("Field mismatch", expectedField, invalid.field)
        return invalid
    }

    private fun assertJsonInvalid(rawJson: String, expectedField: String): PolicyParseResult.Invalid {
        val result = PolicyValidator.parseAndValidate(rawJson)
        assertTrue("Expected Invalid JSON for $expectedField, got $result", result is PolicyParseResult.Invalid)
        val invalid = result as PolicyParseResult.Invalid
        assertEquals("Field mismatch", expectedField, invalid.field)
        return invalid
    }

    @Test
    fun `example_config test vector parses and validates cleanly`() {
        val result = PolicyValidator.parseAndValidate(exampleConfigJson())
        assertTrue("Expected Valid for example_config, got $result", result is PolicyParseResult.Valid)
        val policy = (result as PolicyParseResult.Valid).policy
        assertEquals(1, policy.meta.schemaVersion)
        assertEquals("family.adguard-dns.com", policy.baseline.privateDnsHost)
        assertEquals(listOf("no_config_tethering"), policy.baseline.userRestrictions)
    }

    @Test
    fun `UserManager constants inline real string values in JVM unit tests`() {
        assertEquals("disallow_config_private_dns", UserManager.DISALLOW_CONFIG_PRIVATE_DNS)
        assertEquals("no_config_vpn", UserManager.DISALLOW_CONFIG_VPN)
        assertEquals("no_config_tethering", UserManager.DISALLOW_CONFIG_TETHERING)
        assertEquals("no_safe_boot", UserManager.DISALLOW_SAFE_BOOT)
    }

    @Test
    fun `schema_version must be 1`() {
        assertValid(validPolicy())
        assertInvalid(validPolicy().copy(meta = PolicyMeta(schemaVersion = 0)), "meta.schema_version")
        assertInvalid(validPolicy().copy(meta = PolicyMeta(schemaVersion = 2)), "meta.schema_version")
    }

    @Test
    fun `friction typing_words bounds 20 to 300`() {
        val base = validPolicy()
        assertValid(base.copy(friction = base.friction.copy(typingWords = 20)))
        assertValid(base.copy(friction = base.friction.copy(typingWords = 300)))
        assertInvalid(base.copy(friction = base.friction.copy(typingWords = 19)), "friction.typing_words")
        assertInvalid(base.copy(friction = base.friction.copy(typingWords = 301)), "friction.typing_words")
    }

    @Test
    fun `friction min_typing_seconds bounds 10 to 300`() {
        val base = validPolicy()
        assertValid(base.copy(friction = base.friction.copy(minTypingSeconds = 10)))
        assertValid(base.copy(friction = base.friction.copy(minTypingSeconds = 300)))
        assertInvalid(base.copy(friction = base.friction.copy(minTypingSeconds = 9)), "friction.min_typing_seconds")
        assertInvalid(base.copy(friction = base.friction.copy(minTypingSeconds = 301)), "friction.min_typing_seconds")
    }

    @Test
    fun `friction cooldown_minutes bounds 5 to 1440`() {
        val base = validPolicy()
        assertValid(base.copy(friction = base.friction.copy(cooldownMinutes = 5)))
        assertValid(base.copy(friction = base.friction.copy(cooldownMinutes = 1440)))
        assertInvalid(base.copy(friction = base.friction.copy(cooldownMinutes = 4)), "friction.cooldown_minutes")
        assertInvalid(base.copy(friction = base.friction.copy(cooldownMinutes = 1441)), "friction.cooldown_minutes")
    }

    @Test
    fun `friction claim_window_minutes bounds 5 to 60`() {
        val base = validPolicy()
        assertValid(base.copy(friction = base.friction.copy(claimWindowMinutes = 5)))
        assertValid(base.copy(friction = base.friction.copy(claimWindowMinutes = 60)))
        assertInvalid(base.copy(friction = base.friction.copy(claimWindowMinutes = 4)), "friction.claim_window_minutes")
        assertInvalid(base.copy(friction = base.friction.copy(claimWindowMinutes = 61)), "friction.claim_window_minutes")
    }

    @Test
    fun `friction break_glass_hours bounds 24 to 168`() {
        val base = validPolicy()
        assertValid(base.copy(friction = base.friction.copy(breakGlassHours = 24)))
        assertValid(base.copy(friction = base.friction.copy(breakGlassHours = 168)))
        assertInvalid(base.copy(friction = base.friction.copy(breakGlassHours = 23)), "friction.break_glass_hours")
        assertInvalid(base.copy(friction = base.friction.copy(breakGlassHours = 169)), "friction.break_glass_hours")
    }

    @Test
    fun `friction break_glass_claim_minutes bounds 30 to 240`() {
        val base = validPolicy()
        assertValid(base.copy(friction = base.friction.copy(breakGlassClaimMinutes = 30)))
        assertValid(base.copy(friction = base.friction.copy(breakGlassClaimMinutes = 240)))
        assertInvalid(base.copy(friction = base.friction.copy(breakGlassClaimMinutes = 29)), "friction.break_glass_claim_minutes")
        assertInvalid(base.copy(friction = base.friction.copy(breakGlassClaimMinutes = 241)), "friction.break_glass_claim_minutes")
    }

    @Test
    fun `chrome force_youtube_restrict bounds 0 to 2`() {
        val base = validPolicy()
        for (v in 0..2) {
            assertValid(base.copy(baseline = base.baseline.copy(chrome = base.baseline.chrome.copy(forceYouTubeRestrict = v))))
        }
        assertInvalid(
            base.copy(baseline = base.baseline.copy(chrome = base.baseline.chrome.copy(forceYouTubeRestrict = -1))),
            "baseline.chrome.force_youtube_restrict",
        )
        assertInvalid(
            base.copy(baseline = base.baseline.copy(chrome = base.baseline.chrome.copy(forceYouTubeRestrict = 3))),
            "baseline.chrome.force_youtube_restrict",
        )
    }

    @Test
    fun `chrome incognito_mode_availability bounds 0 to 2`() {
        val base = validPolicy()
        for (v in 0..2) {
            assertValid(base.copy(baseline = base.baseline.copy(chrome = base.baseline.chrome.copy(incognitoModeAvailability = v))))
        }
        assertInvalid(
            base.copy(baseline = base.baseline.copy(chrome = base.baseline.chrome.copy(incognitoModeAvailability = -1))),
            "baseline.chrome.incognito_mode_availability",
        )
        assertInvalid(
            base.copy(baseline = base.baseline.copy(chrome = base.baseline.chrome.copy(incognitoModeAvailability = 3))),
            "baseline.chrome.incognito_mode_availability",
        )
    }

    @Test
    fun `chrome dns_over_https_mode must be off`() {
        val base = validPolicy()
        assertValid(base)
        for (bad in listOf("automatic", "secure", "on", "")) {
            assertInvalid(
                base.copy(baseline = base.baseline.copy(chrome = base.baseline.chrome.copy(dnsOverHttpsMode = bad))),
                "baseline.chrome.dns_over_https_mode",
            )
        }
    }

    @Test
    fun `chrome force_google_safe_search accepts bool and rejects non-bool in JSON`() {
        val base = validPolicy()
        assertValid(base.copy(baseline = base.baseline.copy(chrome = base.baseline.chrome.copy(forceGoogleSafeSearch = false))))
        val badJson = exampleConfigJson().replace("\"force_google_safe_search\":true", "\"force_google_safe_search\":1")
        assertJsonInvalid(badJson, "baseline.chrome.force_google_safe_search")
    }

    @Test
    fun `private_dns_host must be in allowlist`() {
        val base = validPolicy()
        assertValid(base.copy(baseline = base.baseline.copy(privateDnsHost = "family.adguard-dns.com")))
        assertValid(base.copy(baseline = base.baseline.copy(privateDnsHost = "family-filter-dns.cleanbrowsing.org")))
        assertInvalid(base.copy(baseline = base.baseline.copy(privateDnsHost = "dns.google")), "baseline.private_dns_host")
        assertInvalid(base.copy(baseline = base.baseline.copy(privateDnsHost = "family.cloudflare-dns.com")), "baseline.private_dns_host")
        assertInvalid(base.copy(baseline = base.baseline.copy(privateDnsHost = "")), "baseline.private_dns_host")
    }

    @Test
    fun `user_restrictions rejects floor values, no_config_vpn, and unknown restrictions`() {
        val base = validPolicy()
        for (floorRestriction in RestrictionFloor.RESTRICTION_FLOOR) {
            assertInvalid(
                base.copy(baseline = base.baseline.copy(userRestrictions = listOf(floorRestriction))),
                "baseline.user_restrictions[0]",
            )
        }
        assertInvalid(
            base.copy(baseline = base.baseline.copy(userRestrictions = listOf("no_config_vpn"))),
            "baseline.user_restrictions[0]",
        )
        assertInvalid(
            base.copy(baseline = base.baseline.copy(userRestrictions = listOf("no_made_up_restriction"))),
            "baseline.user_restrictions[0]",
        )
    }

    @Test
    fun `schedule extra_restrictions rejects floor values, no_config_vpn, and unknown restrictions`() {
        val base = validPolicy()
        val sched = base.schedules.first()
        assertValid(base.copy(schedules = listOf(sched.copy(extraRestrictions = listOf(UserManager.DISALLOW_FUN)))))
        for (floorRestriction in RestrictionFloor.RESTRICTION_FLOOR) {
            assertInvalid(
                base.copy(schedules = listOf(sched.copy(extraRestrictions = listOf(floorRestriction)))),
                "schedules[0].extra_restrictions[0]",
            )
        }
        assertInvalid(
            base.copy(schedules = listOf(sched.copy(extraRestrictions = listOf("no_config_vpn")))),
            "schedules[0].extra_restrictions[0]",
        )
        assertInvalid(
            base.copy(schedules = listOf(sched.copy(extraRestrictions = listOf("no_unknown_flag")))),
            "schedules[0].extra_restrictions[0]",
        )
    }

    @Test
    fun `schedule times enforce HH_MM bounds, 24_00 end valid, 24_00 start invalid, start == end rejected`() {
        val base = validPolicy()
        val sched = base.schedules.first()

        // Valid boundaries: 00:00..23:59 start, 00:00..24:00 end, midnight wrap
        assertValid(base.copy(schedules = listOf(sched.copy(start = "00:00", end = "24:00"))))
        assertValid(base.copy(schedules = listOf(sched.copy(start = "23:59", end = "00:00"))))
        assertValid(base.copy(schedules = listOf(sched.copy(start = "22:30", end = "06:15"))))

        // 24:00 start invalid
        assertInvalid(base.copy(schedules = listOf(sched.copy(start = "24:00", end = "06:00"))), "schedules[0].start")

        // Out of range / malformed start
        for (badStart in listOf("24:01", "25:00", "09:60", "9:00", "09:0", "09:00:00", "-1:00", "")) {
            assertInvalid(base.copy(schedules = listOf(sched.copy(start = badStart, end = "17:00"))), "schedules[0].start")
        }

        // Out of range / malformed end
        for (badEnd in listOf("24:01", "24:59", "25:00", "17:60", "7:00", "17:00:00", "")) {
            assertInvalid(base.copy(schedules = listOf(sched.copy(start = "09:00", end = badEnd))), "schedules[0].end")
        }

        // start == end rejected
        assertInvalid(base.copy(schedules = listOf(sched.copy(start = "09:00", end = "09:00"))), "schedules[0].end")
        assertInvalid(base.copy(schedules = listOf(sched.copy(start = "00:00", end = "00:00"))), "schedules[0].end")
    }

    @Test
    fun `schedule days must be from mon to sun`() {
        val base = validPolicy()
        val sched = base.schedules.first()
        assertValid(base.copy(schedules = listOf(sched.copy(days = listOf("mon", "tue", "wed", "thu", "fri", "sat", "sun")))))
        assertInvalid(base.copy(schedules = listOf(sched.copy(days = listOf("mon", "monday")))), "schedules[0].days[1]")
        assertInvalid(base.copy(schedules = listOf(sched.copy(days = listOf("Mon")))), "schedules[0].days[0]")
    }

    @Test
    fun `unknown keys in JSON are rejected with field path`() {
        val baseJson = exampleConfigJson()
        assertJsonInvalid(
            baseJson.replace("\"schema_version\":1", "\"schema_version\":1,\"extra\":2"),
            "meta.extra",
        )
        assertJsonInvalid(
            baseJson.replace("\"typing_words\":100", "\"typing_words\":100,\"bogus\":1"),
            "friction.bogus",
        )
        assertJsonInvalid(
            baseJson.replace("\"url_allowlist\":[]", "\"url_allowlist\":[],\"guest\":false"),
            "baseline.chrome.guest",
        )
        assertJsonInvalid(
            baseJson.replace("\"name\":\"deep_work\"", "\"name\":\"deep_work\",\"unknown_sched\":1"),
            "schedules[0].unknown_sched",
        )
        assertJsonInvalid(
            baseJson.replace("{\"baseline\":", "{\"top_extra\":1,\"baseline\":"),
            "top_extra",
        )
    }

    @Test
    fun `floats and scientific notation anywhere in JSON are rejected`() {
        val baseJson = exampleConfigJson()
        assertJsonInvalid(
            baseJson.replace("\"schema_version\":1", "\"schema_version\":1.0"),
            "meta.schema_version",
        )
        assertJsonInvalid(
            baseJson.replace("\"typing_words\":100", "\"typing_words\":100.5"),
            "friction.typing_words",
        )
        assertJsonInvalid(
            baseJson.replace("\"cooldown_minutes\":60", "\"cooldown_minutes\":6e1"),
            "friction.cooldown_minutes",
        )
        assertJsonInvalid(
            baseJson.replace("\"force_youtube_restrict\":2", "\"force_youtube_restrict\":2.0"),
            "baseline.chrome.force_youtube_restrict",
        )
        assertJsonInvalid(
            baseJson.replace("\"url_allowlist\":[]", "\"url_allowlist\":[1.5]"),
            "baseline.chrome.url_allowlist[0]",
        )
        assertJsonInvalid(
            baseJson.replace("\"schedules\":[", "\"schedules\":[1.5,"),
            "schedules[0]",
        )
    }

    @Test
    fun `missing required fields and malformed JSON are rejected`() {
        assertJsonInvalid("{not json", "")
        assertJsonInvalid("[]", "")
        val baseJson = exampleConfigJson()
        assertJsonInvalid(
            baseJson.replace(",\"typing_words\":100", ""),
            "friction.typing_words",
        )
    }

    @Test
    fun `url lists are capped at what Chrome applies, counting schedule extras`() {
        val base = validPolicy()
        fun urls(count: Int) = List(count) { "u$it.example" }
        fun policy(block: Int, allow: Int = 0, vararg extras: Int) = base.copy(
            baseline = base.baseline.copy(
                chrome = base.baseline.chrome.copy(urlBlocklist = urls(block), urlAllowlist = urls(allow)),
            ),
            schedules = extras.map { base.schedules.single().copy(extraUrlBlocklist = urls(it)) },
        )

        assertValid(policy(block = 1000, allow = 1000))
        assertValid(policy(block = 998, allow = 0, 1, 1))
        assertEquals("too_many_entries", assertInvalid(policy(block = 1001), "baseline.chrome.url_blocklist").error)
        assertInvalid(policy(block = 0, allow = 1001), "baseline.chrome.url_allowlist")
        assertInvalid(policy(block = 998, allow = 0, 1, 2), "schedules[1].extra_url_blocklist")
        // Chrome counts repeated entries too.
        val repeated = base.baseline.chrome.copy(urlBlocklist = List(1001) { "tiktok.com" })
        assertInvalid(base.copy(baseline = base.baseline.copy(chrome = repeated)), "baseline.chrome.url_blocklist")
    }
}
