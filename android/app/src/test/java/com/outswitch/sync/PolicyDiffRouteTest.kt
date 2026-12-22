package com.outswitch.sync

import com.outswitch.dpm.PairedKeyStore
import com.outswitch.policy.DiffClassification
import com.outswitch.policy.InstalledPackagesProvider
import com.outswitch.policy.PolicyReconciler
import com.outswitch.policy.PolicyDiffResult
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class PolicyDiffRouteTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private class Harness(
        root: File,
        pairKeyB64: String? = SyncTestFixtures.keyAPubB64(),
        initialEpochSeconds: Long = 1767225600L,
    ) {
        val keyStore = PairedKeyStore(File(root, PairedKeyStore.KEY_FILE_NAME)).also { store ->
            if (pairKeyB64 != null) store.pairBase64(pairKeyB64)
        }
        val policyStore = PolicyStore(File(root, PolicyStore.POLICY_FILE_NAME))
        val gateway = RecordingDevicePolicyGateway(deviceOwner = true)
        val installed: Set<String> = setOf("com.outswitch", "com.android.chrome")
        val epochClock = AtomicLong(initialEpochSeconds)
        val monoClockMs = AtomicLong(1_000_000L)
        val nonceCache = NonceCache(clockMs = { monoClockMs.get() })
        val activityCount = AtomicInteger(0)
        val coordinator = PolicyCoordinator(
            policyStore = policyStore,
            pairedKeyStore = keyStore,
            gateway = gateway,
            installedPackagesProvider = InstalledPackagesProvider { installed },
            nowClock = { Instant.ofEpochSecond(epochClock.get()) },
            accessibilityLiveness = { false },
            accessibilityServiceShipped = { false },
            reconciler = PolicyReconciler(gateway, FakeQuarantineDetector()),
        )
    }

    @Test
    fun `policy diff enforces auth 401 and does not burn nonce on bad signature`() = testApplication {
        val harness = Harness(tempFolder.root)
        application {
            configureOutswitchServer(
                pairedKeyStore = harness.keyStore,
                nonceCache = harness.nonceCache,
                coordinator = harness.coordinator,
                clockEpochSeconds = { harness.epochClock.get() },
                onAuthenticatedRequest = { harness.activityCount.incrementAndGet() },
            )
        }

        val body = SyncTestFixtures.exampleConfigJson()
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        val ts = "1767225600"

        // Unsigned -> 401
        val unsignedResp = client.post("/v1/policy/diff") {
            setBody(body)
        }
        assertEquals(HttpStatusCode.Unauthorized, unsignedResp.status)
        assertEquals(0, harness.activityCount.get())

        // Wrong key -> 401 without burning nonce
        val wrongSig = SyncTestFixtures.signRequest(
            seed = SyncTestFixtures.keyBSeed(),
            method = "POST",
            path = "/v1/policy/diff",
            timestamp = ts,
            nonce = "diff-auth-1",
            body = bodyBytes,
        )
        val wrongResp = client.post("/v1/policy/diff") {
            header(OutswitchServer.HEADER_TIMESTAMP, ts)
            header(OutswitchServer.HEADER_NONCE, "diff-auth-1")
            header(OutswitchServer.HEADER_SIGNATURE, wrongSig)
            setBody(body)
        }
        assertEquals(HttpStatusCode.Unauthorized, wrongResp.status)

        // Valid signature with same nonce -> 200
        val rightSig = SyncTestFixtures.signRequest(
            seed = SyncTestFixtures.keyASeed(),
            method = "POST",
            path = "/v1/policy/diff",
            timestamp = ts,
            nonce = "diff-auth-1",
            body = bodyBytes,
        )
        val rightResp = client.post("/v1/policy/diff") {
            header(OutswitchServer.HEADER_TIMESTAMP, ts)
            header(OutswitchServer.HEADER_NONCE, "diff-auth-1")
            header(OutswitchServer.HEADER_SIGNATURE, rightSig)
            setBody(body)
        }
        assertEquals(HttpStatusCode.OK, rightResp.status)

        // Replayed nonce -> 401
        val replayResp = client.post("/v1/policy/diff") {
            header(OutswitchServer.HEADER_TIMESTAMP, ts)
            header(OutswitchServer.HEADER_NONCE, "diff-auth-1")
            header(OutswitchServer.HEADER_SIGNATURE, rightSig)
            setBody(body)
        }
        assertEquals(HttpStatusCode.Unauthorized, replayResp.status)
    }

    @Test
    fun `policy diff enforces 64 KiB cap with 413 before auth`() {
        val harness = Harness(tempFolder.root)
        val server = embeddedServer(CIO, port = 0, host = "127.0.0.1") {
            configureOutswitchServer(
                pairedKeyStore = harness.keyStore,
                nonceCache = harness.nonceCache,
                coordinator = harness.coordinator,
                clockEpochSeconds = { harness.epochClock.get() },
            )
        }.start(wait = false)

        try {
            val port = runBlocking { server.engine.resolvedConnectors().first().port }
            val http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(3))
                .build()
            val uri = URI.create("http://127.0.0.1:$port/v1/policy/diff")

            val over64KiB = ByteArray(OutswitchServer.MAX_BODY_BYTES + 1) { 'a'.code.toByte() }
            val req = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(5))
                .header(OutswitchServer.HEADER_TIMESTAMP, "1")
                .header(OutswitchServer.HEADER_NONCE, "bad-nonce")
                .header(OutswitchServer.HEADER_SIGNATURE, "bad-sig")
                .POST(HttpRequest.BodyPublishers.ofByteArray(over64KiB))
                .build()
            val resp = http.send(req, HttpResponse.BodyHandlers.ofString())
            assertEquals(413, resp.statusCode())
        } finally {
            server.stop(100, 500)
        }
    }

    @Test
    fun `policy diff validates with 422 same as apply without changing store or calling reconcile`() = testApplication {
        val harness = Harness(tempFolder.root)
        application {
            configureOutswitchServer(
                pairedKeyStore = harness.keyStore,
                nonceCache = harness.nonceCache,
                coordinator = harness.coordinator,
                clockEpochSeconds = { harness.epochClock.get() },
            )
        }

        val ts = "1767225600"
        val invalidBodies = listOf(
            "bad-utf8-marker" to byteArrayOf(0xFF.toByte(), 0xFE.toByte()),
            "invalid-json" to "{broken".toByteArray(Charsets.UTF_8),
            "unknown-field" to SyncTestFixtures.exampleConfigJson()
                .replace("\"typing_words\":100", "\"typing_words\":100,\"bogus\":1")
                .toByteArray(Charsets.UTF_8),
            "bad-bounds" to SyncTestFixtures.exampleConfigJson()
                .replace("\"typing_words\":100", "\"typing_words\":19")
                .toByteArray(Charsets.UTF_8),
            "empty-schedule-window" to SyncTestFixtures.exampleConfigJson()
                .replace("\"start\":\"09:00\"", "\"start\":\"17:00\"")
                .toByteArray(Charsets.UTF_8),
        )

        invalidBodies.forEachIndexed { idx, (label, bytes) ->
            val nonce = "diff-422-$idx"
            val sig = SyncTestFixtures.signRequest(
                SyncTestFixtures.keyASeed(),
                "POST",
                "/v1/policy/diff",
                ts,
                nonce,
                bytes,
            )
            val resp = client.post("/v1/policy/diff") {
                header(OutswitchServer.HEADER_TIMESTAMP, ts)
                header(OutswitchServer.HEADER_NONCE, nonce)
                header(OutswitchServer.HEADER_SIGNATURE, sig)
                setBody(bytes)
            }
            assertEquals("Expected 422 for $label", HttpStatusCode.UnprocessableEntity, resp.status)
            val errJson = Json.parseToJsonElement(resp.bodyAsText()).jsonObject
            assertTrue("Expected error field for $label", errJson.containsKey("error"))
            assertTrue("Expected field key for $label", errJson.containsKey("field"))
        }

        assertNull(harness.policyStore.load())
        assertTrue(harness.gateway.mutatorCalls.isEmpty())
    }

    @Test
    fun `policy diff classifies active vs proposed cleanly and leaves store hash and DPM untouched`() = testApplication {
        val harness = Harness(tempFolder.root)
        application {
            configureOutswitchServer(
                pairedKeyStore = harness.keyStore,
                nonceCache = harness.nonceCache,
                coordinator = harness.coordinator,
                clockEpochSeconds = { harness.epochClock.get() },
            )
        }

        val ts = "1767225600"
        val baseJson = SyncTestFixtures.exampleConfigJson()

        fun postSigned(path: String, nonce: String, body: String) = runBlocking {
            val bytes = body.toByteArray(Charsets.UTF_8)
            val sig = SyncTestFixtures.signRequest(SyncTestFixtures.keyASeed(), "POST", path, ts, nonce, bytes)
            client.post(path) {
                header(OutswitchServer.HEADER_TIMESTAMP, ts)
                header(OutswitchServer.HEADER_NONCE, nonce)
                header(OutswitchServer.HEADER_SIGNATURE, sig)
                header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                setBody(body)
            }
        }

        // 1) No active policy -> TIGHTEN_ONLY, store stays empty, no reconcile
        val noActiveResp = postSigned("/v1/policy/diff", "diff-1", baseJson)
        assertEquals(HttpStatusCode.OK, noActiveResp.status)
        val noActiveObj = Json.parseToJsonElement(noActiveResp.bodyAsText()).jsonObject
        assertEquals("TIGHTEN_ONLY", noActiveObj.getValue("classification").jsonPrimitive.content)
        assertEquals(emptyList<String>(), noActiveObj.getValue("weakened_fields").jsonArray.map { it.jsonPrimitive.content })
        assertNull("diff must not persist active policy", harness.policyStore.load())
        assertTrue("diff must not call DPM mutators", harness.gateway.mutatorCalls.isEmpty())

        // 2) Apply base policy
        val applyResp = postSigned("/v1/policy/apply", "apply-1", baseJson)
        assertEquals(HttpStatusCode.OK, applyResp.status)
        val mutatorCountAfterApply = harness.gateway.mutatorCalls.size
        val activeHashAfterApply = harness.policyStore.load()!!.policyHash
        assertEquals(SyncTestFixtures.exampleConfigHash(), activeHashAfterApply)

        // 3) Diff with whitespace/reformatted identical canonical policy -> NOOP
        val prettySame = "{\n  \"schedules\": ${Json.parseToJsonElement(baseJson).jsonObject["schedules"]},\n" +
            "  \"meta\": ${Json.parseToJsonElement(baseJson).jsonObject["meta"]},\n" +
            "  \"friction\": ${Json.parseToJsonElement(baseJson).jsonObject["friction"]},\n" +
            "  \"baseline\": ${Json.parseToJsonElement(baseJson).jsonObject["baseline"]}\n}"
        val noopResp = postSigned("/v1/policy/diff", "diff-2", prettySame)
        assertEquals(HttpStatusCode.OK, noopResp.status)
        val noopObj = Json.parseToJsonElement(noopResp.bodyAsText()).jsonObject
        assertEquals("NOOP", noopObj.getValue("classification").jsonPrimitive.content)
        assertEquals(emptyList<String>(), noopObj.getValue("weakened_fields").jsonArray.map { it.jsonPrimitive.content })

        // 4) Neutral DNS switch -> TIGHTEN_ONLY
        val dnsSwitchJson = baseJson.replace("family.adguard-dns.com", "family-filter-dns.cleanbrowsing.org")
        val tightenResp = postSigned("/v1/policy/diff", "diff-3", dnsSwitchJson)
        assertEquals(HttpStatusCode.OK, tightenResp.status)
        val tightenObj = Json.parseToJsonElement(tightenResp.bodyAsText()).jsonObject
        assertEquals("TIGHTEN_ONLY", tightenObj.getValue("classification").jsonPrimitive.content)
        assertEquals(emptyList<String>(), tightenObj.getValue("weakened_fields").jsonArray.map { it.jsonPrimitive.content })

        // 5) Loosen multiple fields -> LOOSEN_REQUIRED with sorted unique dotted paths
        val loosenJson = baseJson
            .replace("\"typing_words\":100", "\"typing_words\":50")
            .replace("\"claim_window_minutes\":15", "\"claim_window_minutes\":30")
            .replace("\"start\":\"09:00\"", "\"start\":\"10:00\"")
        val loosenResp = postSigned("/v1/policy/diff", "diff-4", loosenJson)
        assertEquals(HttpStatusCode.OK, loosenResp.status)
        val loosenObj = Json.parseToJsonElement(loosenResp.bodyAsText()).jsonObject
        assertEquals("LOOSEN_REQUIRED", loosenObj.getValue("classification").jsonPrimitive.content)
        assertEquals(
            listOf("friction.claim_window_minutes", "friction.typing_words", "schedules"),
            loosenObj.getValue("weakened_fields").jsonArray.map { it.jsonPrimitive.content },
        )

        // Verify store, policy_hash, and DPM mutator calls remained completely unchanged across all diff calls
        assertEquals(activeHashAfterApply, harness.policyStore.load()!!.policyHash)
        assertEquals(baseJson, harness.policyStore.load()!!.canonicalJson)
        assertEquals(mutatorCountAfterApply, harness.gateway.mutatorCalls.size)
    }

    @Test
    fun `policy diff never reports tightening against a stored policy it cannot read`() {
        val harness = Harness(tempFolder.root)
        val policyFile = File(tempFolder.root, PolicyStore.POLICY_FILE_NAME)

        for (contents in listOf("{", "", """{"meta":{"schema_version":99}}""")) {
            policyFile.writeText(contents)
            val outcome = harness.coordinator.diffPolicy(SyncTestFixtures.exampleConfigJson())
            assertEquals(
                DiffOutcome.Classified(PolicyDiffResult(DiffClassification.LOOSEN_REQUIRED, emptyList())),
                outcome,
            )
        }
    }

    @Test
    fun `a stored policy that fails to read asks for an unlock and does not block apply or status`() {
        val harness = Harness(tempFolder.root)
        val policyFile = File(tempFolder.root, PolicyStore.POLICY_FILE_NAME)
        policyFile.writeText(SyncTestFixtures.exampleConfigJson())
        assumeTrue(policyFile.setReadable(false, false) && !policyFile.canRead())

        assertEquals(
            DiffOutcome.Classified(PolicyDiffResult(DiffClassification.LOOSEN_REQUIRED, emptyList())),
            harness.coordinator.diffPolicy(SyncTestFixtures.exampleConfigJson()),
        )
        assertEquals("", harness.coordinator.readStatus().policyHash)
        assertTrue(harness.coordinator.applyPolicy(SyncTestFixtures.exampleConfigJson()) is ApplyOutcome.Applied)
        assertTrue(harness.coordinator.readStatus().policyHash.isNotEmpty())
    }

    @Test
    fun `allowing a URL that Chrome ignored in an oversized stored list is a loosening`() {
        val harness = Harness(tempFolder.root)
        fun withAllowlist(urls: List<String>) = SyncTestFixtures.exampleConfigJson().replace(
            Regex("\"url_allowlist\":\\[[^]]*]"),
            "\"url_allowlist\":[${urls.joinToString(",") { "\"$it\"" }}]",
        )
        val urls = List(1001) { "u$it.example" }
        PolicyStore.forFilesDir(tempFolder.root).saveCanonical(withAllowlist(urls))

        assertEquals(
            DiffOutcome.Classified(
                PolicyDiffResult(DiffClassification.LOOSEN_REQUIRED, listOf("baseline.chrome.url_allowlist")),
            ),
            harness.coordinator.diffPolicy(withAllowlist(urls.takeLast(1))),
        )
        assertEquals(
            DiffOutcome.Classified(PolicyDiffResult(DiffClassification.TIGHTEN_ONLY, emptyList())),
            harness.coordinator.diffPolicy(withAllowlist(urls.take(1000))),
        )
    }

    @Test
    fun `a stored policy over the URL cap still loads and only new proposals are refused`() {
        val harness = Harness(tempFolder.root)
        val example = SyncTestFixtures.exampleConfigJson()
        val urls = (0..1000).joinToString(",") { "\"u$it.example\"" }
        val oversized = example.replace(Regex("\"url_blocklist\":\\[[^]]*]"), "\"url_blocklist\":[$urls]")
        val store = PolicyStore.forFilesDir(tempFolder.root)
        store.saveCanonical(oversized)

        assertEquals(1001, store.load()?.policy?.baseline?.chrome?.urlBlocklist?.size)
        assertEquals(
            DiffOutcome.Invalid("too_many_entries", "baseline.chrome.url_blocklist"),
            harness.coordinator.diffPolicy(oversized),
        )
    }
}
