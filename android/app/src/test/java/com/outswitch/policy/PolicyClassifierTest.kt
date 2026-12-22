package com.outswitch.policy

import android.os.UserManager
import com.outswitch.crypto.TestVectors
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PolicyClassifierTest {
    private fun basePolicy(): Policy = Policy(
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
            allowedBrowsers = listOf("com.android.chrome", "org.mozilla.firefox"),
            allowedVpns = listOf("com.tailscale.ipn", "com.wireguard.android"),
            hiddenPackages = listOf("com.zhiliaoapp.musically"),
            userRestrictions = listOf(UserManager.DISALLOW_CONFIG_TETHERING),
            accessibilityModules = listOf("instagram_reels", "youtube_shorts"),
            chrome = ChromeConfig(
                forceGoogleSafeSearch = true,
                forceYouTubeRestrict = 2,
                incognitoModeAvailability = 1,
                dnsOverHttpsMode = "off",
                urlBlocklist = listOf("tiktok.com", "youtube.com/shorts"),
                urlAllowlist = listOf("docs.example.com", "help.example.com"),
            ),
        ),
        schedules = listOf(
            ScheduleConfig(
                name = "deep_work",
                days = listOf("mon", "tue", "wed", "thu", "fri"),
                start = "09:00",
                end = "17:00",
                suspendPackages = listOf("com.instagram.android", "com.reddit.frontpage"),
                extraUrlBlocklist = listOf("*?tbm=isch", "*?udm=2"),
                extraRestrictions = listOf(UserManager.DISALLOW_FUN),
            ),
        ),
    )

    private fun schedule(
        name: String = "s",
        days: List<String> = listOf("mon"),
        start: String = "09:00",
        end: String = "17:00",
        suspendPackages: List<String> = emptyList(),
        extraUrlBlocklist: List<String> = emptyList(),
        extraRestrictions: List<String> = emptyList(),
    ): ScheduleConfig = ScheduleConfig(
        name = name,
        days = days,
        start = start,
        end = end,
        suspendPackages = suspendPackages,
        extraUrlBlocklist = extraUrlBlocklist,
        extraRestrictions = extraRestrictions,
    )

    @Test
    fun `matches every shared policy_diff test vector`() {
        val vectors = TestVectors.load()
        val exampleEntry = vectors.getValue("canonical_json").jsonArray
            .first { it.jsonObject.getValue("name").jsonPrimitive.content == "example_config" }
            .jsonObject
        val activeRaw = exampleEntry.getValue("input").toString()
        val activePolicy = (PolicyValidator.parseAndValidate(activeRaw) as PolicyParseResult.Valid).policy

        val cases = vectors.getValue("policy_diff").jsonArray
        assertTrue("Expected non-empty policy_diff test vectors", cases.isNotEmpty())

        for (entry in cases) {
            val obj = entry.jsonObject
            val name = obj.getValue("name").jsonPrimitive.content
            val proposedRaw = obj.getValue("proposed").toString()
            val proposedPolicy = (PolicyValidator.parseAndValidate(proposedRaw) as PolicyParseResult.Valid).policy
            val expectedResp = obj.getValue("response").jsonObject
            val expectedClassification = DiffClassification.valueOf(
                expectedResp.getValue("classification").jsonPrimitive.content,
            )
            val expectedWeakenedFields = expectedResp.getValue("weakened_fields").jsonArray
                .map { it.jsonPrimitive.content }

            val actual = PolicyClassifier.classify(activePolicy, proposedPolicy)
            assertEquals("classification mismatch for $name", expectedClassification, actual.classification)
            assertEquals("weakened_fields mismatch for $name", expectedWeakenedFields, actual.weakenedFields)
        }
    }

    @Test
    fun `no active policy classifies any valid policy as TIGHTEN_ONLY`() {
        val result = PolicyClassifier.classify(active = null, proposed = basePolicy())
        assertEquals(DiffClassification.TIGHTEN_ONLY, result.classification)
        assertEquals(emptyList<String>(), result.weakenedFields)
    }

    @Test
    fun `identical canonical policy classifies as NOOP`() {
        val active = basePolicy()
        val proposed = basePolicy()
        val result = PolicyClassifier.classify(active, proposed)
        assertEquals(DiffClassification.NOOP, result.classification)
        assertEquals(emptyList<String>(), result.weakenedFields)
    }

    @Test
    fun `neutral changes and list reorders classify as TIGHTEN_ONLY not NOOP`() {
        val active = basePolicy()

        // DNS switch between both allowlisted family hosts (both directions)
        val dnsSwitch1 = active.copy(
            baseline = active.baseline.copy(privateDnsHost = "family-filter-dns.cleanbrowsing.org"),
        )
        assertEquals(
            PolicyDiffResult(DiffClassification.TIGHTEN_ONLY, emptyList()),
            PolicyClassifier.classify(active, dnsSwitch1),
        )
        assertEquals(
            PolicyDiffResult(DiffClassification.TIGHTEN_ONLY, emptyList()),
            PolicyClassifier.classify(dnsSwitch1, active),
        )

        // List reorder changes canonical JSON, so TIGHTEN_ONLY (not NOOP)
        val reordered = active.copy(
            baseline = active.baseline.copy(
                accessibilityModules = active.baseline.accessibilityModules.reversed(),
            ),
        )
        assertEquals(
            PolicyDiffResult(DiffClassification.TIGHTEN_ONLY, emptyList()),
            PolicyClassifier.classify(active, reordered),
        )
    }

    @Test
    fun `friction fields tighten and loosen in both directions`() {
        val base = basePolicy()

        // typing_words: increased is tighter, decreased is looser
        assertEquals(
            PolicyDiffResult(DiffClassification.TIGHTEN_ONLY, emptyList()),
            PolicyClassifier.classify(base, base.copy(friction = base.friction.copy(typingWords = 150))),
        )
        assertEquals(
            PolicyDiffResult(DiffClassification.LOOSEN_REQUIRED, listOf("friction.typing_words")),
            PolicyClassifier.classify(base, base.copy(friction = base.friction.copy(typingWords = 99))),
        )

        // min_typing_seconds: increased is tighter, decreased is looser
        assertEquals(
            PolicyDiffResult(DiffClassification.TIGHTEN_ONLY, emptyList()),
            PolicyClassifier.classify(base, base.copy(friction = base.friction.copy(minTypingSeconds = 90))),
        )
        assertEquals(
            PolicyDiffResult(DiffClassification.LOOSEN_REQUIRED, listOf("friction.min_typing_seconds")),
            PolicyClassifier.classify(base, base.copy(friction = base.friction.copy(minTypingSeconds = 74))),
        )

        // cooldown_minutes: increased is tighter, decreased is looser
        assertEquals(
            PolicyDiffResult(DiffClassification.TIGHTEN_ONLY, emptyList()),
            PolicyClassifier.classify(base, base.copy(friction = base.friction.copy(cooldownMinutes = 120))),
        )
        assertEquals(
            PolicyDiffResult(DiffClassification.LOOSEN_REQUIRED, listOf("friction.cooldown_minutes")),
            PolicyClassifier.classify(base, base.copy(friction = base.friction.copy(cooldownMinutes = 59))),
        )

        // claim_window_minutes: DECREASED is tighter, INCREASED is looser
        assertEquals(
            PolicyDiffResult(DiffClassification.TIGHTEN_ONLY, emptyList()),
            PolicyClassifier.classify(base, base.copy(friction = base.friction.copy(claimWindowMinutes = 10))),
        )
        assertEquals(
            PolicyDiffResult(DiffClassification.LOOSEN_REQUIRED, listOf("friction.claim_window_minutes")),
            PolicyClassifier.classify(base, base.copy(friction = base.friction.copy(claimWindowMinutes = 16))),
        )

        // break_glass_hours: increased is tighter, decreased is looser
        assertEquals(
            PolicyDiffResult(DiffClassification.TIGHTEN_ONLY, emptyList()),
            PolicyClassifier.classify(base, base.copy(friction = base.friction.copy(breakGlassHours = 96))),
        )
        assertEquals(
            PolicyDiffResult(DiffClassification.LOOSEN_REQUIRED, listOf("friction.break_glass_hours")),
            PolicyClassifier.classify(base, base.copy(friction = base.friction.copy(breakGlassHours = 71))),
        )

        // break_glass_claim_minutes: DECREASED is tighter, INCREASED is looser
        assertEquals(
            PolicyDiffResult(DiffClassification.TIGHTEN_ONLY, emptyList()),
            PolicyClassifier.classify(base, base.copy(friction = base.friction.copy(breakGlassClaimMinutes = 60))),
        )
        assertEquals(
            PolicyDiffResult(DiffClassification.LOOSEN_REQUIRED, listOf("friction.break_glass_claim_minutes")),
            PolicyClassifier.classify(base, base.copy(friction = base.friction.copy(breakGlassClaimMinutes = 121))),
        )
    }

    @Test
    fun `baseline sets tighten and loosen in both directions`() {
        val base = basePolicy()

        // hidden_packages: adding tighter, removing looser
        assertEquals(
            PolicyDiffResult(DiffClassification.TIGHTEN_ONLY, emptyList()),
            PolicyClassifier.classify(
                base,
                base.copy(baseline = base.baseline.copy(hiddenPackages = base.baseline.hiddenPackages + "com.new.app")),
            ),
        )
        assertEquals(
            PolicyDiffResult(DiffClassification.LOOSEN_REQUIRED, listOf("baseline.hidden_packages")),
            PolicyClassifier.classify(
                base,
                base.copy(baseline = base.baseline.copy(hiddenPackages = emptyList())),
            ),
        )

        // user_restrictions: adding tighter, removing looser
        assertEquals(
            PolicyDiffResult(DiffClassification.TIGHTEN_ONLY, emptyList()),
            PolicyClassifier.classify(
                base,
                base.copy(
                    baseline = base.baseline.copy(
                        userRestrictions = base.baseline.userRestrictions + UserManager.DISALLOW_AIRPLANE_MODE,
                    ),
                ),
            ),
        )
        assertEquals(
            PolicyDiffResult(DiffClassification.LOOSEN_REQUIRED, listOf("baseline.user_restrictions")),
            PolicyClassifier.classify(
                base,
                base.copy(baseline = base.baseline.copy(userRestrictions = emptyList())),
            ),
        )

        // accessibility_modules: adding tighter, removing looser
        assertEquals(
            PolicyDiffResult(DiffClassification.TIGHTEN_ONLY, emptyList()),
            PolicyClassifier.classify(
                base,
                base.copy(
                    baseline = base.baseline.copy(
                        accessibilityModules = base.baseline.accessibilityModules + "snapchat_spotlight",
                    ),
                ),
            ),
        )
        assertEquals(
            PolicyDiffResult(DiffClassification.LOOSEN_REQUIRED, listOf("baseline.accessibility_modules")),
            PolicyClassifier.classify(
                base,
                base.copy(baseline = base.baseline.copy(accessibilityModules = listOf("instagram_reels"))),
            ),
        )

        // chrome.url_blocklist: adding tighter, removing looser
        assertEquals(
            PolicyDiffResult(DiffClassification.TIGHTEN_ONLY, emptyList()),
            PolicyClassifier.classify(
                base,
                base.copy(
                    baseline = base.baseline.copy(
                        chrome = base.baseline.chrome.copy(urlBlocklist = base.baseline.chrome.urlBlocklist + "x.com"),
                    ),
                ),
            ),
        )
        assertEquals(
            PolicyDiffResult(DiffClassification.LOOSEN_REQUIRED, listOf("baseline.chrome.url_blocklist")),
            PolicyClassifier.classify(
                base,
                base.copy(
                    baseline = base.baseline.copy(
                        chrome = base.baseline.chrome.copy(urlBlocklist = listOf("tiktok.com")),
                    ),
                ),
            ),
        )

        // allowed_browsers: removing tighter, adding looser
        assertEquals(
            PolicyDiffResult(DiffClassification.TIGHTEN_ONLY, emptyList()),
            PolicyClassifier.classify(
                base,
                base.copy(baseline = base.baseline.copy(allowedBrowsers = listOf("com.android.chrome"))),
            ),
        )
        assertEquals(
            PolicyDiffResult(DiffClassification.LOOSEN_REQUIRED, listOf("baseline.allowed_browsers")),
            PolicyClassifier.classify(
                base,
                base.copy(
                    baseline = base.baseline.copy(
                        allowedBrowsers = base.baseline.allowedBrowsers + "com.brave.browser",
                    ),
                ),
            ),
        )

        // allowed_vpns: removing tighter, adding looser
        assertEquals(
            PolicyDiffResult(DiffClassification.TIGHTEN_ONLY, emptyList()),
            PolicyClassifier.classify(
                base,
                base.copy(baseline = base.baseline.copy(allowedVpns = listOf("com.tailscale.ipn"))),
            ),
        )
        assertEquals(
            PolicyDiffResult(DiffClassification.LOOSEN_REQUIRED, listOf("baseline.allowed_vpns")),
            PolicyClassifier.classify(
                base,
                base.copy(
                    baseline = base.baseline.copy(allowedVpns = base.baseline.allowedVpns + "org.strongswan.android"),
                ),
            ),
        )

        // chrome.url_allowlist: removing tighter, adding looser
        assertEquals(
            PolicyDiffResult(DiffClassification.TIGHTEN_ONLY, emptyList()),
            PolicyClassifier.classify(
                base,
                base.copy(
                    baseline = base.baseline.copy(
                        chrome = base.baseline.chrome.copy(urlAllowlist = listOf("docs.example.com")),
                    ),
                ),
            ),
        )
        assertEquals(
            PolicyDiffResult(DiffClassification.LOOSEN_REQUIRED, listOf("baseline.chrome.url_allowlist")),
            PolicyClassifier.classify(
                base,
                base.copy(
                    baseline = base.baseline.copy(
                        chrome = base.baseline.chrome.copy(
                            urlAllowlist = base.baseline.chrome.urlAllowlist + "extra.example.com",
                        ),
                    ),
                ),
            ),
        )
    }

    @Test
    fun `chrome scalar rules tighten and loosen including all incognito transitions`() {
        val base = basePolicy()
        fun withChrome(transform: (ChromeConfig) -> ChromeConfig): Policy =
            base.copy(baseline = base.baseline.copy(chrome = transform(base.baseline.chrome)))

        // force_google_safe_search: false -> true is tighter, true -> false is looser
        val safeOff = withChrome { it.copy(forceGoogleSafeSearch = false) }
        val safeOn = withChrome { it.copy(forceGoogleSafeSearch = true) }
        assertEquals(
            PolicyDiffResult(DiffClassification.TIGHTEN_ONLY, emptyList()),
            PolicyClassifier.classify(safeOff, safeOn),
        )
        assertEquals(
            PolicyDiffResult(DiffClassification.LOOSEN_REQUIRED, listOf("baseline.chrome.force_google_safe_search")),
            PolicyClassifier.classify(safeOn, safeOff),
        )

        // force_youtube_restrict: 0 < 1 < 2
        val yt0 = withChrome { it.copy(forceYouTubeRestrict = 0) }
        val yt1 = withChrome { it.copy(forceYouTubeRestrict = 1) }
        val yt2 = withChrome { it.copy(forceYouTubeRestrict = 2) }
        assertEquals(DiffClassification.TIGHTEN_ONLY, PolicyClassifier.classify(yt0, yt1).classification)
        assertEquals(DiffClassification.TIGHTEN_ONLY, PolicyClassifier.classify(yt1, yt2).classification)
        assertEquals(DiffClassification.TIGHTEN_ONLY, PolicyClassifier.classify(yt0, yt2).classification)
        assertEquals(
            PolicyDiffResult(DiffClassification.LOOSEN_REQUIRED, listOf("baseline.chrome.force_youtube_restrict")),
            PolicyClassifier.classify(yt2, yt1),
        )
        assertEquals(
            PolicyDiffResult(DiffClassification.LOOSEN_REQUIRED, listOf("baseline.chrome.force_youtube_restrict")),
            PolicyClassifier.classify(yt1, yt0),
        )

        // incognito_mode_availability: only -> 1 is tighter; 0 <-> 2 and 1 -> 0/2 are looser
        val inc0 = withChrome { it.copy(incognitoModeAvailability = 0) }
        val inc1 = withChrome { it.copy(incognitoModeAvailability = 1) }
        val inc2 = withChrome { it.copy(incognitoModeAvailability = 2) }

        assertEquals(DiffClassification.NOOP, PolicyClassifier.classify(inc0, inc0).classification)
        assertEquals(DiffClassification.NOOP, PolicyClassifier.classify(inc1, inc1).classification)
        assertEquals(DiffClassification.NOOP, PolicyClassifier.classify(inc2, inc2).classification)

        assertEquals(DiffClassification.TIGHTEN_ONLY, PolicyClassifier.classify(inc0, inc1).classification)
        assertEquals(DiffClassification.TIGHTEN_ONLY, PolicyClassifier.classify(inc2, inc1).classification)

        for ((oldP, newP) in listOf(inc1 to inc0, inc1 to inc2, inc0 to inc2, inc2 to inc0)) {
            assertEquals(
                PolicyDiffResult(
                    DiffClassification.LOOSEN_REQUIRED,
                    listOf("baseline.chrome.incognito_mode_availability"),
                ),
                PolicyClassifier.classify(oldP, newP),
            )
        }
    }

    @Test
    fun `schedule rewrites, shifts, baseline promotions and demotions`() {
        val base = basePolicy()

        // Equivalent schedule rewrite: rename + split 09:00-17:00 into 09:00-12:00 + 12:00-17:00 + reorder days
        val split = base.copy(
            schedules = listOf(
                base.schedules[0].copy(
                    name = "morning",
                    days = listOf("fri", "thu", "wed", "tue", "mon"),
                    start = "09:00",
                    end = "12:00",
                ),
                base.schedules[0].copy(
                    name = "afternoon",
                    days = listOf("mon", "tue", "wed", "thu", "fri"),
                    start = "12:00",
                    end = "17:00",
                ),
            ),
        )
        assertEquals(
            PolicyDiffResult(DiffClassification.TIGHTEN_ONLY, emptyList()),
            PolicyClassifier.classify(base, split),
        )
        assertEquals(
            PolicyDiffResult(DiffClassification.TIGHTEN_ONLY, emptyList()),
            PolicyClassifier.classify(split, base),
        )

        // Shifting window 09:00-17:00 -> 10:00-18:00 is LOOSEN_REQUIRED with "schedules"
        val shifted = base.copy(
            schedules = listOf(base.schedules[0].copy(start = "10:00", end = "18:00")),
        )
        assertEquals(
            PolicyDiffResult(DiffClassification.LOOSEN_REQUIRED, listOf("schedules")),
            PolicyClassifier.classify(base, shifted),
        )

        // Expanding window 09:00-17:00 -> 08:00-18:00 is TIGHTEN_ONLY
        val expanded = base.copy(
            schedules = listOf(base.schedules[0].copy(start = "08:00", end = "18:00")),
        )
        assertEquals(
            PolicyDiffResult(DiffClassification.TIGHTEN_ONLY, emptyList()),
            PolicyClassifier.classify(base, expanded),
        )

        // Moving package from schedule suspend_packages into baseline.hidden_packages is TIGHTEN_ONLY
        val movedPkgToHidden = base.copy(
            baseline = base.baseline.copy(
                hiddenPackages = base.baseline.hiddenPackages + "com.instagram.android",
            ),
            schedules = listOf(
                base.schedules[0].copy(suspendPackages = listOf("com.reddit.frontpage")),
            ),
        )
        assertEquals(
            PolicyDiffResult(DiffClassification.TIGHTEN_ONLY, emptyList()),
            PolicyClassifier.classify(base, movedPkgToHidden),
        )

        // Moving package from baseline.hidden_packages into a 24/7 schedule suspend_packages is LOOSEN_REQUIRED ("baseline.hidden_packages")
        val demotedPkgTo24x7Schedule = base.copy(
            baseline = base.baseline.copy(hiddenPackages = emptyList()),
            schedules = base.schedules + schedule(
                name = "always_suspend",
                days = listOf("mon", "tue", "wed", "thu", "fri", "sat", "sun"),
                start = "00:00",
                end = "24:00",
                suspendPackages = listOf("com.zhiliaoapp.musically"),
            ),
        )
        assertEquals(
            PolicyDiffResult(DiffClassification.LOOSEN_REQUIRED, listOf("baseline.hidden_packages")),
            PolicyClassifier.classify(base, demotedPkgTo24x7Schedule),
        )

        // Moving URL from schedule extra_url_blocklist into baseline.chrome.url_blocklist is TIGHTEN_ONLY
        val promotedUrl = base.copy(
            baseline = base.baseline.copy(
                chrome = base.baseline.chrome.copy(
                    urlBlocklist = base.baseline.chrome.urlBlocklist + "*?tbm=isch",
                ),
            ),
            schedules = listOf(
                base.schedules[0].copy(extraUrlBlocklist = listOf("*?udm=2")),
            ),
        )
        assertEquals(
            PolicyDiffResult(DiffClassification.TIGHTEN_ONLY, emptyList()),
            PolicyClassifier.classify(base, promotedUrl),
        )

        // Moving restriction from schedule extra_restrictions into baseline.user_restrictions is TIGHTEN_ONLY
        val promotedRestriction = base.copy(
            baseline = base.baseline.copy(
                userRestrictions = base.baseline.userRestrictions + UserManager.DISALLOW_FUN,
            ),
            schedules = listOf(
                base.schedules[0].copy(extraRestrictions = emptyList()),
            ),
        )
        assertEquals(
            PolicyDiffResult(DiffClassification.TIGHTEN_ONLY, emptyList()),
            PolicyClassifier.classify(base, promotedRestriction),
        )

        // Replacing baseline URL with full-week scheduled coverage is TIGHTEN_ONLY; a 1-minute gap is LOOSEN_REQUIRED
        val allDays = listOf("mon", "tue", "wed", "thu", "fri", "sat", "sun")
        val fullWeekUrl = base.copy(
            baseline = base.baseline.copy(
                chrome = base.baseline.chrome.copy(urlBlocklist = listOf("youtube.com/shorts")),
            ),
            schedules = base.schedules + schedule(
                name = "always_url",
                days = allDays,
                start = "00:00",
                end = "24:00",
                extraUrlBlocklist = listOf("tiktok.com"),
            ),
        )
        assertEquals(
            PolicyDiffResult(DiffClassification.TIGHTEN_ONLY, emptyList()),
            PolicyClassifier.classify(base, fullWeekUrl),
        )
        val oneMinGapUrl = fullWeekUrl.copy(
            schedules = base.schedules + schedule(
                name = "mon_sat",
                days = listOf("mon", "tue", "wed", "thu", "fri", "sat"),
                start = "00:00",
                end = "24:00",
                extraUrlBlocklist = listOf("tiktok.com"),
            ) + schedule(
                name = "sun_minus_one",
                days = listOf("sun"),
                start = "00:00",
                end = "23:59",
                extraUrlBlocklist = listOf("tiktok.com"),
            ),
        )
        assertEquals(
            PolicyDiffResult(DiffClassification.LOOSEN_REQUIRED, listOf("baseline.chrome.url_blocklist")),
            PolicyClassifier.classify(base, oneMinGapUrl),
        )

        // Replacing baseline restriction with full-week scheduled coverage is TIGHTEN_ONLY; a 1-minute gap is LOOSEN_REQUIRED
        val fullWeekRestriction = base.copy(
            baseline = base.baseline.copy(userRestrictions = emptyList()),
            schedules = base.schedules + schedule(
                name = "always_restriction",
                days = allDays,
                start = "00:00",
                end = "24:00",
                extraRestrictions = listOf(UserManager.DISALLOW_CONFIG_TETHERING),
            ),
        )
        assertEquals(
            PolicyDiffResult(DiffClassification.TIGHTEN_ONLY, emptyList()),
            PolicyClassifier.classify(base, fullWeekRestriction),
        )
        val oneMinGapRestriction = fullWeekRestriction.copy(
            schedules = base.schedules + schedule(
                name = "tue_sun",
                days = listOf("tue", "wed", "thu", "fri", "sat", "sun"),
                start = "00:00",
                end = "24:00",
                extraRestrictions = listOf(UserManager.DISALLOW_CONFIG_TETHERING),
            ) + schedule(
                name = "mon_minus_first_minute",
                days = listOf("mon"),
                start = "00:01",
                end = "24:00",
                extraRestrictions = listOf(UserManager.DISALLOW_CONFIG_TETHERING),
            ),
        )
        assertEquals(
            PolicyDiffResult(DiffClassification.LOOSEN_REQUIRED, listOf("baseline.user_restrictions")),
            PolicyClassifier.classify(base, oneMinGapRestriction),
        )

        // Moving baseline URL into partial schedule -> LOOSEN_REQUIRED with baseline path
        val demotedUrl = base.copy(
            baseline = base.baseline.copy(
                chrome = base.baseline.chrome.copy(urlBlocklist = listOf("youtube.com/shorts")),
            ),
            schedules = listOf(
                base.schedules[0].copy(
                    extraUrlBlocklist = base.schedules[0].extraUrlBlocklist + "tiktok.com",
                ),
            ),
        )
        assertEquals(
            PolicyDiffResult(DiffClassification.LOOSEN_REQUIRED, listOf("baseline.chrome.url_blocklist")),
            PolicyClassifier.classify(base, demotedUrl),
        )

        // Moving baseline restriction into partial schedule -> LOOSEN_REQUIRED with baseline path
        val demotedRestriction = base.copy(
            baseline = base.baseline.copy(userRestrictions = emptyList()),
            schedules = listOf(
                base.schedules[0].copy(
                    extraRestrictions = base.schedules[0].extraRestrictions + UserManager.DISALLOW_CONFIG_TETHERING,
                ),
            ),
        )
        assertEquals(
            PolicyDiffResult(DiffClassification.LOOSEN_REQUIRED, listOf("baseline.user_restrictions")),
            PolicyClassifier.classify(base, demotedRestriction),
        )
    }

    @Test
    fun `overnight schedule week wrap sun to mon and midnight boundaries`() {
        val base = basePolicy().copy(schedules = emptyList())

        val sunOvernight = base.copy(
            schedules = listOf(
                schedule(
                    name = "night",
                    days = listOf("sun"),
                    start = "22:00",
                    end = "06:00",
                    suspendPackages = listOf("com.instagram.android"),
                    extraUrlBlocklist = listOf("night.example"),
                    extraRestrictions = listOf(UserManager.DISALLOW_FUN),
                ),
            ),
        )
        val equivalentSplitWrap = base.copy(
            schedules = listOf(
                schedule(
                    name = "sun_late",
                    days = listOf("sun"),
                    start = "22:00",
                    end = "24:00",
                    suspendPackages = listOf("com.instagram.android"),
                    extraUrlBlocklist = listOf("night.example"),
                    extraRestrictions = listOf(UserManager.DISALLOW_FUN),
                ),
                schedule(
                    name = "mon_early",
                    days = listOf("mon"),
                    start = "00:00",
                    end = "06:00",
                    suspendPackages = listOf("com.instagram.android"),
                    extraUrlBlocklist = listOf("night.example"),
                    extraRestrictions = listOf(UserManager.DISALLOW_FUN),
                ),
            ),
        )
        assertEquals(
            PolicyDiffResult(DiffClassification.TIGHTEN_ONLY, emptyList()),
            PolicyClassifier.classify(sunOvernight, equivalentSplitWrap),
        )
        assertEquals(
            PolicyDiffResult(DiffClassification.TIGHTEN_ONLY, emptyList()),
            PolicyClassifier.classify(equivalentSplitWrap, sunOvernight),
        )

        // Missing 1 minute on Monday morning (05:59) -> LOOSEN_REQUIRED ("schedules")
        val shortWrap = base.copy(
            schedules = listOf(
                sunOvernight.schedules[0].copy(end = "05:59"),
            ),
        )
        assertEquals(
            PolicyDiffResult(DiffClassification.LOOSEN_REQUIRED, listOf("schedules")),
            PolicyClassifier.classify(sunOvernight, shortWrap),
        )
        // Expanding 06:00 -> 06:01 -> TIGHTEN_ONLY
        val longerWrap = base.copy(
            schedules = listOf(
                sunOvernight.schedules[0].copy(end = "06:01"),
            ),
        )
        assertEquals(
            PolicyDiffResult(DiffClassification.TIGHTEN_ONLY, emptyList()),
            PolicyClassifier.classify(sunOvernight, longerWrap),
        )
    }

    @Test
    fun `effective unions across overlapping schedules and baseline`() {
        val base = basePolicy().copy(
            baseline = basePolicy().baseline.copy(
                hiddenPackages = listOf("com.always.hidden"),
                userRestrictions = listOf(UserManager.DISALLOW_CONFIG_TETHERING),
                chrome = basePolicy().baseline.chrome.copy(urlBlocklist = listOf("always.example")),
            ),
            schedules = listOf(
                schedule(
                    name = "s1",
                    days = listOf("tue"),
                    start = "09:00",
                    end = "15:00",
                    suspendPackages = listOf("com.pkg.a", "com.always.hidden"),
                    extraUrlBlocklist = listOf("u1.example", "always.example"),
                    extraRestrictions = listOf(UserManager.DISALLOW_FUN),
                ),
                schedule(
                    name = "s2",
                    days = listOf("tue"),
                    start = "12:00",
                    end = "18:00",
                    suspendPackages = listOf("com.pkg.a"),
                    extraUrlBlocklist = listOf("u1.example"),
                    extraRestrictions = listOf(UserManager.DISALLOW_FUN),
                ),
            ),
        )

        // Removing redundant baseline items from schedules + shrinking s1 to 09:00-12:00 while s2 covers 12:00-18:00 -> TIGHTEN_ONLY
        val unionPreserved = base.copy(
            schedules = listOf(
                schedule(
                    name = "s1_trimmed",
                    days = listOf("tue"),
                    start = "09:00",
                    end = "12:00",
                    suspendPackages = listOf("com.pkg.a"),
                    extraUrlBlocklist = listOf("u1.example"),
                    extraRestrictions = listOf(UserManager.DISALLOW_FUN),
                ),
                base.schedules[1],
            ),
        )
        assertEquals(
            PolicyDiffResult(DiffClassification.TIGHTEN_ONLY, emptyList()),
            PolicyClassifier.classify(base, unionPreserved),
        )

        // Leaving a 1-minute gap at 11:59-12:00 -> LOOSEN_REQUIRED ("schedules")
        val unionGap = unionPreserved.copy(
            schedules = listOf(
                unionPreserved.schedules[0].copy(end = "11:59"),
                unionPreserved.schedules[1],
            ),
        )
        assertEquals(
            PolicyDiffResult(DiffClassification.LOOSEN_REQUIRED, listOf("schedules")),
            PolicyClassifier.classify(base, unionGap),
        )
    }

    @Test
    fun `mixed tightening and loosening returns sorted unique weakened_fields`() {
        val active = basePolicy()
        val mixed = active.copy(
            friction = active.friction.copy(
                typingWords = 200, // tightened
                cooldownMinutes = 30, // weakened
                claimWindowMinutes = 30, // weakened
            ),
            baseline = active.baseline.copy(
                allowedBrowsers = active.baseline.allowedBrowsers + "com.brave.browser", // weakened
                hiddenPackages = emptyList(), // weakened
                chrome = active.baseline.chrome.copy(
                    forceYouTubeRestrict = 1, // weakened
                ),
            ),
            schedules = listOf(
                active.schedules[0].copy(start = "10:00", end = "17:00"), // weakened
            ),
        )

        val result = PolicyClassifier.classify(active, mixed)
        assertEquals(DiffClassification.LOOSEN_REQUIRED, result.classification)
        assertEquals(
            listOf(
                "baseline.allowed_browsers",
                "baseline.chrome.force_youtube_restrict",
                "baseline.hidden_packages",
                "friction.claim_window_minutes",
                "friction.cooldown_minutes",
                "schedules",
            ),
            result.weakenedFields,
        )
    }

    @Test
    fun `unknown direction fields fail closed to LOOSEN_REQUIRED`() {
        val active = basePolicy()

        // meta.schema_version change has no defined direction -> fail closed
        assertEquals(
            PolicyDiffResult(DiffClassification.LOOSEN_REQUIRED, listOf("meta.schema_version")),
            PolicyClassifier.classify(active, active.copy(meta = PolicyMeta(schemaVersion = 2))),
        )

        // dns_over_https_mode change has no defined direction -> fail closed
        assertEquals(
            PolicyDiffResult(DiffClassification.LOOSEN_REQUIRED, listOf("baseline.chrome.dns_over_https_mode")),
            PolicyClassifier.classify(
                active,
                active.copy(
                    baseline = active.baseline.copy(
                        chrome = active.baseline.chrome.copy(dnsOverHttpsMode = "automatic"),
                    ),
                ),
            ),
        )

        // unallowlisted private_dns_host change -> fail closed
        assertEquals(
            PolicyDiffResult(DiffClassification.LOOSEN_REQUIRED, listOf("baseline.private_dns_host")),
            PolicyClassifier.classify(
                active,
                active.copy(baseline = active.baseline.copy(privateDnsHost = "dns.google")),
            ),
        )

        // out-of-bounds incognito value change -> fail closed
        assertEquals(
            PolicyDiffResult(
                DiffClassification.LOOSEN_REQUIRED,
                listOf("baseline.chrome.incognito_mode_availability"),
            ),
            PolicyClassifier.classify(
                active,
                active.copy(
                    baseline = active.baseline.copy(
                        chrome = active.baseline.chrome.copy(incognitoModeAvailability = 9),
                    ),
                ),
            ),
        )
    }
}
