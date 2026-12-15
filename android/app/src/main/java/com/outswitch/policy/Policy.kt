package com.outswitch.policy

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

data class Policy(
    val meta: PolicyMeta,
    val friction: FrictionConfig,
    val baseline: BaselineConfig,
    val schedules: List<ScheduleConfig>,
) {
    companion object {
        fun parse(rawJson: String): PolicyParseResult = PolicyParser.parse(rawJson)
    }
}

data class PolicyMeta(
    val schemaVersion: Int,
)

data class FrictionConfig(
    val typingWords: Int,
    val minTypingSeconds: Int,
    val cooldownMinutes: Int,
    val claimWindowMinutes: Int,
    val breakGlassHours: Int,
    val breakGlassClaimMinutes: Int,
)

data class BaselineConfig(
    val privateDnsHost: String,
    val allowedBrowsers: List<String>,
    val allowedVpns: List<String>,
    val hiddenPackages: List<String>,
    val userRestrictions: List<String>,
    val accessibilityModules: List<String>,
    val chrome: ChromeConfig,
)

data class ChromeConfig(
    val forceGoogleSafeSearch: Boolean,
    val forceYouTubeRestrict: Int,
    val incognitoModeAvailability: Int,
    val dnsOverHttpsMode: String,
    val urlBlocklist: List<String>,
    val urlAllowlist: List<String>,
)

data class ScheduleConfig(
    val name: String,
    val days: List<String>,
    val start: String,
    val end: String,
    val suspendPackages: List<String>,
    val extraUrlBlocklist: List<String>,
    val extraRestrictions: List<String>,
)

sealed interface PolicyParseResult {
    data class Valid(val policy: Policy) : PolicyParseResult
    data class Invalid(val error: String, val field: String) : PolicyParseResult
}

internal object PolicyParser {
    private val ROOT_KEYS = setOf("meta", "friction", "baseline", "schedules")
    private val META_KEYS = setOf("schema_version")
    private val FRICTION_KEYS = setOf(
        "typing_words",
        "min_typing_seconds",
        "cooldown_minutes",
        "claim_window_minutes",
        "break_glass_hours",
        "break_glass_claim_minutes",
    )
    private val BASELINE_KEYS = setOf(
        "private_dns_host",
        "allowed_browsers",
        "allowed_vpns",
        "hidden_packages",
        "user_restrictions",
        "accessibility_modules",
        "chrome",
    )
    private val CHROME_KEYS = setOf(
        "force_google_safe_search",
        "force_youtube_restrict",
        "incognito_mode_availability",
        "dns_over_https_mode",
        "url_blocklist",
        "url_allowlist",
    )
    private val SCHEDULE_KEYS = setOf(
        "name",
        "days",
        "start",
        "end",
        "suspend_packages",
        "extra_url_blocklist",
        "extra_restrictions",
    )

    private class ParseFailure(val error: String, val field: String) : RuntimeException()

    fun parse(rawJson: String): PolicyParseResult {
        val element = try {
            Json.parseToJsonElement(rawJson)
        } catch (_: SerializationException) {
            return PolicyParseResult.Invalid("invalid_json", "")
        } catch (_: IllegalArgumentException) {
            return PolicyParseResult.Invalid("invalid_json", "")
        }

        return try {
            val root = expectObject(element, "")
            rejectUnknownKeys(root, ROOT_KEYS, "")

            val metaObj = expectObject(requireKey(root, "meta", ""), "meta")
            rejectUnknownKeys(metaObj, META_KEYS, "meta")
            val meta = PolicyMeta(
                schemaVersion = expectInt(requireKey(metaObj, "schema_version", "meta"), "meta.schema_version"),
            )

            val frictionObj = expectObject(requireKey(root, "friction", ""), "friction")
            rejectUnknownKeys(frictionObj, FRICTION_KEYS, "friction")
            val friction = FrictionConfig(
                typingWords = expectInt(requireKey(frictionObj, "typing_words", "friction"), "friction.typing_words"),
                minTypingSeconds = expectInt(requireKey(frictionObj, "min_typing_seconds", "friction"), "friction.min_typing_seconds"),
                cooldownMinutes = expectInt(requireKey(frictionObj, "cooldown_minutes", "friction"), "friction.cooldown_minutes"),
                claimWindowMinutes = expectInt(requireKey(frictionObj, "claim_window_minutes", "friction"), "friction.claim_window_minutes"),
                breakGlassHours = expectInt(requireKey(frictionObj, "break_glass_hours", "friction"), "friction.break_glass_hours"),
                breakGlassClaimMinutes = expectInt(requireKey(frictionObj, "break_glass_claim_minutes", "friction"), "friction.break_glass_claim_minutes"),
            )

            val baselineObj = expectObject(requireKey(root, "baseline", ""), "baseline")
            rejectUnknownKeys(baselineObj, BASELINE_KEYS, "baseline")

            val chromeObj = expectObject(requireKey(baselineObj, "chrome", "baseline"), "baseline.chrome")
            rejectUnknownKeys(chromeObj, CHROME_KEYS, "baseline.chrome")
            val chrome = ChromeConfig(
                forceGoogleSafeSearch = expectBoolean(
                    requireKey(chromeObj, "force_google_safe_search", "baseline.chrome"),
                    "baseline.chrome.force_google_safe_search",
                ),
                forceYouTubeRestrict = expectInt(
                    requireKey(chromeObj, "force_youtube_restrict", "baseline.chrome"),
                    "baseline.chrome.force_youtube_restrict",
                ),
                incognitoModeAvailability = expectInt(
                    requireKey(chromeObj, "incognito_mode_availability", "baseline.chrome"),
                    "baseline.chrome.incognito_mode_availability",
                ),
                dnsOverHttpsMode = expectString(
                    requireKey(chromeObj, "dns_over_https_mode", "baseline.chrome"),
                    "baseline.chrome.dns_over_https_mode",
                ),
                urlBlocklist = expectStringList(
                    requireKey(chromeObj, "url_blocklist", "baseline.chrome"),
                    "baseline.chrome.url_blocklist",
                ),
                urlAllowlist = expectStringList(
                    requireKey(chromeObj, "url_allowlist", "baseline.chrome"),
                    "baseline.chrome.url_allowlist",
                ),
            )

            val baseline = BaselineConfig(
                privateDnsHost = expectString(
                    requireKey(baselineObj, "private_dns_host", "baseline"),
                    "baseline.private_dns_host",
                ),
                allowedBrowsers = expectStringList(
                    requireKey(baselineObj, "allowed_browsers", "baseline"),
                    "baseline.allowed_browsers",
                ),
                allowedVpns = expectStringList(
                    requireKey(baselineObj, "allowed_vpns", "baseline"),
                    "baseline.allowed_vpns",
                ),
                hiddenPackages = expectStringList(
                    requireKey(baselineObj, "hidden_packages", "baseline"),
                    "baseline.hidden_packages",
                ),
                userRestrictions = expectStringList(
                    requireKey(baselineObj, "user_restrictions", "baseline"),
                    "baseline.user_restrictions",
                ),
                accessibilityModules = expectStringList(
                    requireKey(baselineObj, "accessibility_modules", "baseline"),
                    "baseline.accessibility_modules",
                ),
                chrome = chrome,
            )

            val schedulesArr = expectArray(requireKey(root, "schedules", ""), "schedules")
            val schedules = schedulesArr.mapIndexed { idx, item ->
                val prefix = "schedules[$idx]"
                val obj = expectObject(item, prefix)
                rejectUnknownKeys(obj, SCHEDULE_KEYS, prefix)
                ScheduleConfig(
                    name = expectString(requireKey(obj, "name", prefix), "$prefix.name"),
                    days = expectStringList(requireKey(obj, "days", prefix), "$prefix.days"),
                    start = expectString(requireKey(obj, "start", prefix), "$prefix.start"),
                    end = expectString(requireKey(obj, "end", prefix), "$prefix.end"),
                    suspendPackages = expectStringList(requireKey(obj, "suspend_packages", prefix), "$prefix.suspend_packages"),
                    extraUrlBlocklist = expectStringList(requireKey(obj, "extra_url_blocklist", prefix), "$prefix.extra_url_blocklist"),
                    extraRestrictions = expectStringList(requireKey(obj, "extra_restrictions", prefix), "$prefix.extra_restrictions"),
                )
            }

            PolicyParseResult.Valid(
                Policy(
                    meta = meta,
                    friction = friction,
                    baseline = baseline,
                    schedules = schedules,
                ),
            )
        } catch (e: ParseFailure) {
            PolicyParseResult.Invalid(e.error, e.field)
        }
    }

    private fun joinPath(prefix: String, key: String): String =
        if (prefix.isEmpty()) key else "$prefix.$key"

    private fun rejectUnknownKeys(obj: JsonObject, allowed: Set<String>, prefix: String) {
        val unknown = obj.keys.firstOrNull { it !in allowed }
        if (unknown != null) {
            throw ParseFailure("unknown_field", joinPath(prefix, unknown))
        }
    }

    private fun requireKey(obj: JsonObject, key: String, prefix: String): JsonElement =
        obj[key] ?: throw ParseFailure("missing_field", joinPath(prefix, key))

    private fun expectObject(element: JsonElement, field: String): JsonObject {
        if (element is JsonPrimitive) rejectIfFloatPrimitive(element, field)
        return element as? JsonObject ?: throw ParseFailure("invalid_type", field)
    }

    private fun expectArray(element: JsonElement, field: String): JsonArray {
        if (element is JsonPrimitive) rejectIfFloatPrimitive(element, field)
        return element as? JsonArray ?: throw ParseFailure("invalid_type", field)
    }

    private fun rejectIfFloatPrimitive(primitive: JsonPrimitive, field: String) {
        if (!primitive.isString && primitive !is JsonNull && primitive.booleanOrNull == null) {
            val content = primitive.content
            if (content.contains('.') || content.contains('e') || content.contains('E')) {
                throw ParseFailure("float_not_allowed", field)
            }
        }
    }

    private fun expectInt(element: JsonElement, field: String): Int {
        val primitive = element as? JsonPrimitive ?: throw ParseFailure("invalid_type", field)
        if (primitive is JsonNull || primitive.isString || primitive.booleanOrNull != null) {
            throw ParseFailure("invalid_type", field)
        }
        rejectIfFloatPrimitive(primitive, field)
        val big = primitive.content.toBigIntegerOrNull()
            ?: throw ParseFailure("invalid_type", field)
        if (big < Int.MIN_VALUE.toBigInteger() || big > Int.MAX_VALUE.toBigInteger()) {
            throw ParseFailure("out_of_range", field)
        }
        return big.toInt()
    }

    private fun expectBoolean(element: JsonElement, field: String): Boolean {
        val primitive = element as? JsonPrimitive ?: throw ParseFailure("invalid_type", field)
        if (primitive is JsonNull || primitive.isString) {
            throw ParseFailure("invalid_type", field)
        }
        rejectIfFloatPrimitive(primitive, field)
        return primitive.booleanOrNull ?: throw ParseFailure("invalid_type", field)
    }

    private fun expectString(element: JsonElement, field: String): String {
        val primitive = element as? JsonPrimitive ?: throw ParseFailure("invalid_type", field)
        if (primitive is JsonNull) {
            throw ParseFailure("invalid_type", field)
        }
        rejectIfFloatPrimitive(primitive, field)
        if (!primitive.isString) {
            throw ParseFailure("invalid_type", field)
        }
        return primitive.content
    }

    private fun expectStringList(element: JsonElement, field: String): List<String> {
        val arr = expectArray(element, field)
        return arr.mapIndexed { idx, item -> expectString(item, "$field[$idx]") }
    }
}
