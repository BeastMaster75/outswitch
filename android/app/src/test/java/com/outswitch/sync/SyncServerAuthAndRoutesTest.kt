package com.outswitch.sync

import android.os.UserManager
import com.outswitch.crypto.TestVectors
import com.outswitch.dpm.PairedKeyStore
import com.outswitch.policy.InstalledPackagesProvider
import com.outswitch.policy.PolicyReconciler
import com.outswitch.policy.RestrictionFloor
import io.ktor.client.request.get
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.Instant
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class SyncServerAuthAndRoutesTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun newHttp11Client(): HttpClient = HttpClient.newBuilder()
        .version(HttpClient.Version.HTTP_1_1)
        .connectTimeout(Duration.ofSeconds(3))
        .build()

    private class TestHarness(
        root: File,
        pairKeyB64: String? = SyncTestFixtures.keyAPubB64(),
        initialEpochSeconds: Long = 1767225600L,
        installedPackages: Set<String> = setOf(
            "com.outswitch",
            "com.android.chrome",
            "com.zhiliaoapp.musically",
            "org.mozilla.firefox",
        ),
        dpmInstalledPackages: MutableSet<String>? = installedPackages.toMutableSet(),
        deviceOwner: Boolean = true,
    ) {
        val keyStore = PairedKeyStore(File(root, PairedKeyStore.KEY_FILE_NAME)).also { store ->
            if (pairKeyB64 != null) store.pairBase64(pairKeyB64)
        }
        val policyStore = PolicyStore(File(root, PolicyStore.POLICY_FILE_NAME))
        val gateway = RecordingDevicePolicyGateway(
            deviceOwner = deviceOwner,
            dpmInstalledPackages = dpmInstalledPackages,
        )
        var installed: Set<String> = installedPackages
        var accessibilityAlive: Boolean = true
        var accessibilityServiceShipped: Boolean = true
        val epochClock = AtomicLong(initialEpochSeconds)
        val monoClockMs = AtomicLong(1_000_000L)
        val nonceCache = NonceCache(clockMs = { monoClockMs.get() })
        val activityCount = AtomicInteger(0)
        val coordinator = PolicyCoordinator(
            policyStore = policyStore,
            pairedKeyStore = keyStore,
            gateway = gateway,
            installedPackagesProvider = InstalledPackagesProvider { installed },
            accessibilityLiveness = { accessibilityAlive },
            accessibilityServiceShipped = { accessibilityServiceShipped },
            reconciler = PolicyReconciler(gateway, FakeQuarantineDetector()),
            nowClock = { Instant.ofEpochSecond(epochClock.get()) },
        )
    }

    @Test
    fun `valid test vectors from schemas are accepted for status and policy apply`() = testApplication {
        val vectors = TestVectors.load().getValue("signing").jsonObject.getValue("valid").jsonArray
        val statusVec = vectors[0].jsonObject
        val applyVec = vectors[1].jsonObject

        val harness = TestHarness(
            root = tempFolder.root,
            initialEpochSeconds = statusVec.getValue("timestamp").jsonPrimitive.content.toLong(),
        )
        application {
            configureOutswitchServer(
                pairedKeyStore = harness.keyStore,
                nonceCache = harness.nonceCache,
                coordinator = harness.coordinator,
                clockEpochSeconds = { harness.epochClock.get() },
                onAuthenticatedRequest = { harness.activityCount.incrementAndGet() },
            )
        }

        val statusResp = client.get(statusVec.getValue("path").jsonPrimitive.content) {
            header(OutswitchServer.HEADER_TIMESTAMP, statusVec.getValue("timestamp").jsonPrimitive.content)
            header(OutswitchServer.HEADER_NONCE, statusVec.getValue("nonce").jsonPrimitive.content)
            header(OutswitchServer.HEADER_SIGNATURE, statusVec.getValue("signature_b64").jsonPrimitive.content)
        }
        assertEquals(HttpStatusCode.OK, statusResp.status)
        assertEquals(1, harness.activityCount.get())

        harness.epochClock.set(applyVec.getValue("timestamp").jsonPrimitive.content.toLong())
        val applyResp = client.post(applyVec.getValue("path").jsonPrimitive.content) {
            header(OutswitchServer.HEADER_TIMESTAMP, applyVec.getValue("timestamp").jsonPrimitive.content)
            header(OutswitchServer.HEADER_NONCE, applyVec.getValue("nonce").jsonPrimitive.content)
            header(OutswitchServer.HEADER_SIGNATURE, applyVec.getValue("signature_b64").jsonPrimitive.content)
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody(applyVec.getValue("body_utf8").jsonPrimitive.content)
        }
        assertEquals(HttpStatusCode.OK, applyResp.status)
        val applyJson = Json.parseToJsonElement(applyResp.bodyAsText()).jsonObject
        assertEquals(SyncTestFixtures.exampleConfigHash(), applyJson.getValue("policy_hash").jsonPrimitive.content)
        assertEquals(2, harness.activityCount.get())
    }

    @Test
    fun `unsigned, unpaired, and wrong-key altered vector requests return 401 and do not burn nonces`() = testApplication {
        val vectors = TestVectors.load().getValue("signing").jsonObject.getValue("valid").jsonArray
        val statusVec = vectors[0].jsonObject
        val vecTs = statusVec.getValue("timestamp").jsonPrimitive.content
        val vecNonce = statusVec.getValue("nonce").jsonPrimitive.content
        val vecSig = statusVec.getValue("signature_b64").jsonPrimitive.content

        // 1) Wrong key paired (key_b paired, request signed with key_a vector)
        val wrongKeyDir = tempFolder.newFolder("wrong_key")
        val wrongKeyHarness = TestHarness(
            root = wrongKeyDir,
            pairKeyB64 = SyncTestFixtures.keyBPubB64(),
            initialEpochSeconds = vecTs.toLong(),
        )
        // 2) Right key paired (key_a) for unsigned and altered-vector tests
        val rightKeyDir = tempFolder.newFolder("right_key")
        val rightKeyHarness = TestHarness(
            root = rightKeyDir,
            pairKeyB64 = SyncTestFixtures.keyAPubB64(),
            initialEpochSeconds = vecTs.toLong(),
        )

        application {
            configureOutswitchServer(
                pairedKeyStore = rightKeyHarness.keyStore,
                nonceCache = rightKeyHarness.nonceCache,
                coordinator = rightKeyHarness.coordinator,
                clockEpochSeconds = { rightKeyHarness.epochClock.get() },
                onAuthenticatedRequest = { rightKeyHarness.activityCount.incrementAndGet() },
            )
        }

        // Unsigned request
        val unsigned = client.get("/v1/status")
        assertEquals(HttpStatusCode.Unauthorized, unsigned.status)
        assertEquals(0, rightKeyHarness.activityCount.get())

        // Altered vector: changed nonce with original signature -> 401
        val alteredNonce = client.get("/v1/status") {
            header(OutswitchServer.HEADER_TIMESTAMP, vecTs)
            header(OutswitchServer.HEADER_NONCE, "00000000-0000-4000-8000-000000000000")
            header(OutswitchServer.HEADER_SIGNATURE, vecSig)
        }
        assertEquals(HttpStatusCode.Unauthorized, alteredNonce.status)

        // Altered vector: changed body with key_a apply signature -> 401
        val applyVec = vectors[1].jsonObject
        val applyTs = applyVec.getValue("timestamp").jsonPrimitive.content
        val applyNonce = applyVec.getValue("nonce").jsonPrimitive.content
        val applySig = applyVec.getValue("signature_b64").jsonPrimitive.content
        val alteredBody = applyVec.getValue("body_utf8").jsonPrimitive.content.replace("deep_work", "shallow")
        rightKeyHarness.epochClock.set(applyTs.toLong())
        val alteredBodyResp = client.post("/v1/policy/apply") {
            header(OutswitchServer.HEADER_TIMESTAMP, applyTs)
            header(OutswitchServer.HEADER_NONCE, applyNonce)
            header(OutswitchServer.HEADER_SIGNATURE, applySig)
            setBody(alteredBody)
        }
        assertEquals(HttpStatusCode.Unauthorized, alteredBodyResp.status)
        // Failed signature must NOT burn applyNonce: sending unaltered vector succeeds!
        val unalteredAfterFailure = client.post("/v1/policy/apply") {
            header(OutswitchServer.HEADER_TIMESTAMP, applyTs)
            header(OutswitchServer.HEADER_NONCE, applyNonce)
            header(OutswitchServer.HEADER_SIGNATURE, applySig)
            setBody(applyVec.getValue("body_utf8").jsonPrimitive.content)
        }
        assertEquals(HttpStatusCode.OK, unalteredAfterFailure.status)

        // Altered vector: signed with key_b against key_a server using the same nonce as statusVec
        val wrongKeySig = SyncTestFixtures.signRequest(
            seed = SyncTestFixtures.keyBSeed(),
            method = "GET",
            path = "/v1/status",
            timestamp = vecTs,
            nonce = vecNonce,
            body = ByteArray(0),
        )
        rightKeyHarness.epochClock.set(vecTs.toLong())
        val wrongKeyResp = client.get("/v1/status") {
            header(OutswitchServer.HEADER_TIMESTAMP, vecTs)
            header(OutswitchServer.HEADER_NONCE, vecNonce)
            header(OutswitchServer.HEADER_SIGNATURE, wrongKeySig)
        }
        assertEquals(HttpStatusCode.Unauthorized, wrongKeyResp.status)
        assertEquals(1, rightKeyHarness.activityCount.get())

        // Still not burned by wrong-key request: valid key_a vector with vecNonce succeeds!
        val validStatus = client.get("/v1/status") {
            header(OutswitchServer.HEADER_TIMESTAMP, vecTs)
            header(OutswitchServer.HEADER_NONCE, vecNonce)
            header(OutswitchServer.HEADER_SIGNATURE, vecSig)
        }
        assertEquals(HttpStatusCode.OK, validStatus.status)
    }

    @Test
    fun `vector signed by key_a is rejected with 401 when key_b is paired`() = testApplication {
        val vectors = TestVectors.load().getValue("signing").jsonObject.getValue("valid").jsonArray
        val statusVec = vectors[0].jsonObject
        val vecTs = statusVec.getValue("timestamp").jsonPrimitive.content
        val vecNonce = statusVec.getValue("nonce").jsonPrimitive.content
        val vecSig = statusVec.getValue("signature_b64").jsonPrimitive.content

        val wrongKeyHarness = TestHarness(
            root = tempFolder.root,
            pairKeyB64 = SyncTestFixtures.keyBPubB64(),
            initialEpochSeconds = vecTs.toLong(),
        )
        application {
            configureOutswitchServer(
                pairedKeyStore = wrongKeyHarness.keyStore,
                nonceCache = wrongKeyHarness.nonceCache,
                coordinator = wrongKeyHarness.coordinator,
                clockEpochSeconds = { wrongKeyHarness.epochClock.get() },
            )
        }
        val resp = client.get("/v1/status") {
            header(OutswitchServer.HEADER_TIMESTAMP, vecTs)
            header(OutswitchServer.HEADER_NONCE, vecNonce)
            header(OutswitchServer.HEADER_SIGNATURE, vecSig)
        }
        assertEquals(HttpStatusCode.Unauthorized, resp.status)
        assertEquals(0, wrongKeyHarness.nonceCache.size())
    }

    @Test
    fun `unpaired server rejects even validly signed requests with 401`() = testApplication {
        val harness = TestHarness(root = tempFolder.root, pairKeyB64 = null, initialEpochSeconds = 1767225600L)
        application {
            configureOutswitchServer(
                pairedKeyStore = harness.keyStore,
                nonceCache = harness.nonceCache,
                coordinator = harness.coordinator,
                clockEpochSeconds = { harness.epochClock.get() },
            )
        }
        val ts = "1767225600"
        val nonce = "unpaired-nonce-1"
        val sig = SyncTestFixtures.signRequest(SyncTestFixtures.keyASeed(), "GET", "/v1/status", ts, nonce, ByteArray(0))
        val resp = client.get("/v1/status") {
            header(OutswitchServer.HEADER_TIMESTAMP, ts)
            header(OutswitchServer.HEADER_NONCE, nonce)
            header(OutswitchServer.HEADER_SIGNATURE, sig)
        }
        assertEquals(HttpStatusCode.Unauthorized, resp.status)
    }

    @Test
    fun `timestamp skew boundary accepts +-60s and rejects +-61s`() = testApplication {
        val skewCases = TestVectors.load().getValue("timestamp_skew").jsonObject.getValue("cases").jsonArray
        val harness = TestHarness(root = tempFolder.root)
        application {
            configureOutswitchServer(
                pairedKeyStore = harness.keyStore,
                nonceCache = harness.nonceCache,
                coordinator = harness.coordinator,
                clockEpochSeconds = { harness.epochClock.get() },
            )
        }

        skewCases.forEachIndexed { idx, entry ->
            val obj = entry.jsonObject
            val phoneNow = obj.getValue("phone_now").jsonPrimitive.content.toLong()
            val ts = obj.getValue("timestamp").jsonPrimitive.content
            val expected = obj.getValue("expected").jsonPrimitive.content
            val nonce = "skew-nonce-$idx"
            harness.epochClock.set(phoneNow)
            val sig = SyncTestFixtures.signRequest(SyncTestFixtures.keyASeed(), "GET", "/v1/status", ts, nonce, ByteArray(0))

            val resp = client.get("/v1/status") {
                header(OutswitchServer.HEADER_TIMESTAMP, ts)
                header(OutswitchServer.HEADER_NONCE, nonce)
                header(OutswitchServer.HEADER_SIGNATURE, sig)
            }
            if (expected == "accept") {
                assertEquals("Expected 200 for ts=$ts now=$phoneNow", HttpStatusCode.OK, resp.status)
            } else {
                assertEquals("Expected 401 for ts=$ts now=$phoneNow", HttpStatusCode.Unauthorized, resp.status)
            }
        }
    }

    @Test
    fun `replayed nonce is rejected within 2 minutes`() = testApplication {
        val harness = TestHarness(root = tempFolder.root, initialEpochSeconds = 1767225600L)
        application {
            configureOutswitchServer(
                pairedKeyStore = harness.keyStore,
                nonceCache = harness.nonceCache,
                coordinator = harness.coordinator,
                clockEpochSeconds = { harness.epochClock.get() },
            )
        }
        val ts = "1767225600"
        val nonce = "replay-nonce-1"
        val sig = SyncTestFixtures.signRequest(SyncTestFixtures.keyASeed(), "GET", "/v1/status", ts, nonce, ByteArray(0))

        val first = client.get("/v1/status") {
            header(OutswitchServer.HEADER_TIMESTAMP, ts)
            header(OutswitchServer.HEADER_NONCE, nonce)
            header(OutswitchServer.HEADER_SIGNATURE, sig)
        }
        assertEquals(HttpStatusCode.OK, first.status)

        harness.monoClockMs.addAndGet(119_000L)
        val replay = client.get("/v1/status") {
            header(OutswitchServer.HEADER_TIMESTAMP, ts)
            header(OutswitchServer.HEADER_NONCE, nonce)
            header(OutswitchServer.HEADER_SIGNATURE, sig)
        }
        assertEquals(HttpStatusCode.Unauthorized, replay.status)
    }

    @Test
    fun `oversized request over 64 KiB returns 413 before auth and bounded streaming rejects chunked huge body`() {
        val harness = TestHarness(root = tempFolder.root, initialEpochSeconds = 1767225600L)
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
            val http = newHttp11Client()
            val uri = URI.create("http://127.0.0.1:$port/v1/policy/apply")

            // 1) Exactly 65536 bytes passes size cap (fails 422 JSON validation, not 413)
            val exact64KiB = ("{" + " ".repeat(OutswitchServer.MAX_BODY_BYTES - 2) + "}").toByteArray(Charsets.UTF_8)
            assertEquals(OutswitchServer.MAX_BODY_BYTES, exact64KiB.size)
            val ts = "1767225600"
            val sig64 = SyncTestFixtures.signRequest(SyncTestFixtures.keyASeed(), "POST", "/v1/policy/apply", ts, "n-64", exact64KiB)
            val req64 = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(5))
                .header(OutswitchServer.HEADER_TIMESTAMP, ts)
                .header(OutswitchServer.HEADER_NONCE, "n-64")
                .header(OutswitchServer.HEADER_SIGNATURE, sig64)
                .POST(HttpRequest.BodyPublishers.ofByteArray(exact64KiB))
                .build()
            val resp64 = http.send(req64, HttpResponse.BodyHandlers.ofString())
            assertEquals(422, resp64.statusCode())

            // 2) 65537 bytes WITH invalid/stale auth headers must still return 413 (size check comes first!)
            val over64KiB = ByteArray(OutswitchServer.MAX_BODY_BYTES + 1) { 'a'.code.toByte() }
            val reqOver = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(5))
                .header(OutswitchServer.HEADER_TIMESTAMP, "1") // stale!
                .header(OutswitchServer.HEADER_NONCE, "n-64") // reused!
                .header(OutswitchServer.HEADER_SIGNATURE, "bad-sig") // bad signature!
                .POST(HttpRequest.BodyPublishers.ofByteArray(over64KiB))
                .build()
            val respOver = http.send(reqOver, HttpResponse.BodyHandlers.ofString())
            assertEquals(413, respOver.statusCode())

            // 3) Chunked streaming body (no Content-Length) exceeding 64 KiB is aborted at cap -> 413
            val totalReadByServerLimit = AtomicInteger(0)
            val chunkedStream = object : InputStream() {
                var sent = 0
                val max = 512 * 1024
                override fun read(): Int {
                    if (sent >= max) return -1
                    sent++
                    totalReadByServerLimit.incrementAndGet()
                    return 'x'.code
                }
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (sent >= max) return -1
                    val n = minOf(len, 4096, max - sent)
                    java.util.Arrays.fill(b, off, off + n, 'x'.code.toByte())
                    sent += n
                    totalReadByServerLimit.addAndGet(n)
                    return n
                }
            }
            val reqChunked = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(5))
                .POST(HttpRequest.BodyPublishers.ofInputStream { chunkedStream })
                .build()
            val respChunked = http.send(reqChunked, HttpResponse.BodyHandlers.ofString())
            assertEquals(413, respChunked.statusCode())
        } finally {
            server.stop(100, 500)
        }
    }

    @Test
    fun `concurrent replay of same validly signed request allows only one 200 and rejects all others with 401`() {
        val harness = TestHarness(root = tempFolder.root, initialEpochSeconds = 1767225600L)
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
            val http = newHttp11Client()
            val uri = URI.create("http://127.0.0.1:$port/v1/status")
            val ts = "1767225600"
            val nonce = "concurrent-replay-nonce"
            val sig = SyncTestFixtures.signRequest(SyncTestFixtures.keyASeed(), "GET", "/v1/status", ts, nonce, ByteArray(0))

            val threads = 16
            val barrier = CyclicBarrier(threads)
            val pool = Executors.newFixedThreadPool(threads)
            val futures = (0 until threads).map {
                pool.submit(Callable {
                    val req = HttpRequest.newBuilder(uri)
                        .timeout(Duration.ofSeconds(5))
                        .header(OutswitchServer.HEADER_TIMESTAMP, ts)
                        .header(OutswitchServer.HEADER_NONCE, nonce)
                        .header(OutswitchServer.HEADER_SIGNATURE, sig)
                        .GET()
                        .build()
                    barrier.await()
                    http.send(req, HttpResponse.BodyHandlers.ofString()).statusCode()
                })
            }
            val statuses = futures.map { it.get() }
            pool.shutdownNow()

            assertEquals("Exactly one request must succeed", 1, statuses.count { it == 200 })
            assertEquals("All other concurrent replays must return 401", threads - 1, statuses.count { it == 401 })
        } finally {
            server.stop(100, 500)
        }
    }

    @Test
    fun `policy apply validates before persisting and persists atomically before reconcile runs`() = testApplication {
        val harness = TestHarness(root = tempFolder.root, initialEpochSeconds = 1767225600L)
        var diskHashSeenInsideReconcile: String? = null
        harness.gateway.onAnyMutator = {
            if (diskHashSeenInsideReconcile == null) {
                diskHashSeenInsideReconcile = harness.policyStore.load()?.policyHash
            }
        }

        application {
            configureOutswitchServer(
                pairedKeyStore = harness.keyStore,
                nonceCache = harness.nonceCache,
                coordinator = harness.coordinator,
                clockEpochSeconds = { harness.epochClock.get() },
            )
        }

        // 1) Invalid policy -> 422 {"error":..., "field":...}, nothing persisted, reconcile NOT called
        val badPolicy = SyncTestFixtures.exampleConfigJson().replace(""""typing_words":100""", """"typing_words":19""")
        val badBytes = badPolicy.toByteArray(Charsets.UTF_8)
        val badSig = SyncTestFixtures.signRequest(SyncTestFixtures.keyASeed(), "POST", "/v1/policy/apply", "1767225600", "bad-1", badBytes)
        val badResp = client.post("/v1/policy/apply") {
            header(OutswitchServer.HEADER_TIMESTAMP, "1767225600")
            header(OutswitchServer.HEADER_NONCE, "bad-1")
            header(OutswitchServer.HEADER_SIGNATURE, badSig)
            setBody(badPolicy)
        }
        assertEquals(HttpStatusCode.UnprocessableEntity, badResp.status)
        val errJson = Json.parseToJsonElement(badResp.bodyAsText()).jsonObject
        assertEquals("out_of_range", errJson.getValue("error").jsonPrimitive.content)
        assertEquals("friction.typing_words", errJson.getValue("field").jsonPrimitive.content)
        assertNull("Invalid policy must not be persisted", harness.policyStore.load())
        assertTrue("Invalid policy must not invoke reconciler", harness.gateway.mutatorCalls.isEmpty())

        // 2) Valid policy -> persisted atomically BEFORE reconcile runs
        val goodPolicy = SyncTestFixtures.exampleConfigJson()
        val goodBytes = goodPolicy.toByteArray(Charsets.UTF_8)
        val goodSig = SyncTestFixtures.signRequest(SyncTestFixtures.keyASeed(), "POST", "/v1/policy/apply", "1767225600", "good-1", goodBytes)
        val goodResp = client.post("/v1/policy/apply") {
            header(OutswitchServer.HEADER_TIMESTAMP, "1767225600")
            header(OutswitchServer.HEADER_NONCE, "good-1")
            header(OutswitchServer.HEADER_SIGNATURE, goodSig)
            setBody(goodPolicy)
        }
        assertEquals(HttpStatusCode.OK, goodResp.status)
        val okJson = Json.parseToJsonElement(goodResp.bodyAsText()).jsonObject
        assertEquals(SyncTestFixtures.exampleConfigHash(), okJson.getValue("policy_hash").jsonPrimitive.content)
        assertEquals(
            "Policy must already be persisted on disk when reconcile() mutators run",
            SyncTestFixtures.exampleConfigHash(),
            diskHashSeenInsideReconcile,
        )
    }

    @Test
    fun `concurrent apply and reconcile serialize so disk and DPM never diverge`() {
        val harness = TestHarness(root = tempFolder.root, initialEpochSeconds = 1767225600L)
        val policyA = SyncTestFixtures.exampleConfigJson()
        val policyB = policyA.replace("family.adguard-dns.com", "family-filter-dns.cleanbrowsing.org")

        val enteredFirstMutator = CompletableDeferred<Unit>()
        val releaseFirstMutator = CompletableDeferred<Unit>()
        val firstRun = AtomicInteger(0)
        harness.gateway.onAnyMutator = {
            if (firstRun.incrementAndGet() == 1) {
                enteredFirstMutator.complete(Unit)
                runBlocking { releaseFirstMutator.await() }
            }
        }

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
            val http = newHttp11Client()
            val uri = URI.create("http://127.0.0.1:$port/v1/policy/apply")
            val pool = Executors.newFixedThreadPool(2)

            val futA = pool.submit(Callable {
                val bytes = policyA.toByteArray(Charsets.UTF_8)
                val sig = SyncTestFixtures.signRequest(SyncTestFixtures.keyASeed(), "POST", "/v1/policy/apply", "1767225600", "ser-a", bytes)
                http.send(
                    HttpRequest.newBuilder(uri)
                        .timeout(Duration.ofSeconds(5))
                        .header(OutswitchServer.HEADER_TIMESTAMP, "1767225600")
                        .header(OutswitchServer.HEADER_NONCE, "ser-a")
                        .header(OutswitchServer.HEADER_SIGNATURE, sig)
                        .POST(HttpRequest.BodyPublishers.ofByteArray(bytes))
                        .build(),
                    HttpResponse.BodyHandlers.ofString(),
                ).statusCode()
            })

            runBlocking { enteredFirstMutator.await() }

            val futB = pool.submit(Callable {
                val bytes = policyB.toByteArray(Charsets.UTF_8)
                val sig = SyncTestFixtures.signRequest(SyncTestFixtures.keyASeed(), "POST", "/v1/policy/apply", "1767225600", "ser-b", bytes)
                http.send(
                    HttpRequest.newBuilder(uri)
                        .timeout(Duration.ofSeconds(5))
                        .header(OutswitchServer.HEADER_TIMESTAMP, "1767225600")
                        .header(OutswitchServer.HEADER_NONCE, "ser-b")
                        .header(OutswitchServer.HEADER_SIGNATURE, sig)
                        .POST(HttpRequest.BodyPublishers.ofByteArray(bytes))
                        .build(),
                    HttpResponse.BodyHandlers.ofString(),
                ).statusCode()
            })

            // Let B reach the coordinator lock while A is still inside reconcile(), then release A.
            Thread.sleep(150)
            releaseFirstMutator.complete(Unit)

            assertEquals(200, futA.get())
            assertEquals(200, futB.get())
            pool.shutdownNow()

            // Disk policy and DPM DNS state must match!
            val storedDns = harness.policyStore.load()!!.policy.baseline.privateDnsHost
            assertEquals(storedDns, harness.gateway.getGlobalPrivateDnsHost())
        } finally {
            server.stop(100, 500)
        }
    }

    @Test
    fun `status reports actual device state and reflects external drift without v0_2 fields`() = testApplication {
        val harness = TestHarness(
            root = tempFolder.root,
            initialEpochSeconds = 1767225600L,
            installedPackages = setOf(
                "com.outswitch",
                "com.android.chrome",
                "com.zhiliaoapp.musically",
                "org.mozilla.firefox",
            ),
            deviceOwner = true,
        )
        application {
            configureOutswitchServer(
                pairedKeyStore = harness.keyStore,
                nonceCache = harness.nonceCache,
                coordinator = harness.coordinator,
                clockEpochSeconds = { harness.epochClock.get() },
            )
        }

        // Before any policy applied
        val s1Sig = SyncTestFixtures.signRequest(SyncTestFixtures.keyASeed(), "GET", "/v1/status", "1767225600", "st-1", ByteArray(0))
        val s1 = client.get("/v1/status") {
            header(OutswitchServer.HEADER_TIMESTAMP, "1767225600")
            header(OutswitchServer.HEADER_NONCE, "st-1")
            header(OutswitchServer.HEADER_SIGNATURE, s1Sig)
        }
        assertEquals(HttpStatusCode.OK, s1.status)
        val j1 = Json.parseToJsonElement(s1.bodyAsText()).jsonObject
        assertEquals(
            setOf("schema_version", "device_owner", "policy_hash", "private_dns", "hidden_count", "accessibility_alive"),
            j1.keys,
        )
        assertEquals(1, j1.getValue("schema_version").jsonPrimitive.int)
        assertTrue(j1.getValue("device_owner").jsonPrimitive.boolean)
        assertEquals("", j1.getValue("policy_hash").jsonPrimitive.content)
        assertEquals("", j1.getValue("private_dns").jsonPrimitive.content)
        assertEquals(0, j1.getValue("hidden_count").jsonPrimitive.int)
        assertTrue(j1.getValue("accessibility_alive").jsonPrimitive.boolean)

        // Apply policy: 2 of the 4 hidden_packages are installed -> actual hidden_count = 2
        val policyJson = SyncTestFixtures.exampleConfigJson()
        val applySig = SyncTestFixtures.signRequest(
            SyncTestFixtures.keyASeed(),
            "POST",
            "/v1/policy/apply",
            "1767225600",
            "ap-1",
            policyJson.toByteArray(Charsets.UTF_8),
        )
        assertEquals(
            HttpStatusCode.OK,
            client.post("/v1/policy/apply") {
                header(OutswitchServer.HEADER_TIMESTAMP, "1767225600")
                header(OutswitchServer.HEADER_NONCE, "ap-1")
                header(OutswitchServer.HEADER_SIGNATURE, applySig)
                setBody(policyJson)
            }.status,
        )

        val s2Sig = SyncTestFixtures.signRequest(SyncTestFixtures.keyASeed(), "GET", "/v1/status", "1767225600", "st-2", ByteArray(0))
        val s2 = client.get("/v1/status") {
            header(OutswitchServer.HEADER_TIMESTAMP, "1767225600")
            header(OutswitchServer.HEADER_NONCE, "st-2")
            header(OutswitchServer.HEADER_SIGNATURE, s2Sig)
        }
        val j2 = Json.parseToJsonElement(s2.bodyAsText()).jsonObject
        assertEquals(SyncTestFixtures.exampleConfigHash(), j2.getValue("policy_hash").jsonPrimitive.content)
        assertEquals("family.adguard-dns.com", j2.getValue("private_dns").jsonPrimitive.content)
        assertEquals(2, j2.getValue("hidden_count").jsonPrimitive.int)

        // Simulate external drift: one hidden app unhidden and DNS cleared
        harness.gateway.hiddenPackageSet.remove("org.mozilla.firefox")
        harness.gateway.dnsHostState = null
        val s3Sig = SyncTestFixtures.signRequest(SyncTestFixtures.keyASeed(), "GET", "/v1/status", "1767225600", "st-3", ByteArray(0))
        val s3 = client.get("/v1/status") {
            header(OutswitchServer.HEADER_TIMESTAMP, "1767225600")
            header(OutswitchServer.HEADER_NONCE, "st-3")
            header(OutswitchServer.HEADER_SIGNATURE, s3Sig)
        }
        val j3 = Json.parseToJsonElement(s3.bodyAsText()).jsonObject
        assertEquals("", j3.getValue("private_dns").jsonPrimitive.content)
        assertEquals(1, j3.getValue("hidden_count").jsonPrimitive.int)

        // Not Device Owner -> reports false cleanly without crashing
        harness.gateway.deviceOwner = false
        val s4Sig = SyncTestFixtures.signRequest(SyncTestFixtures.keyASeed(), "GET", "/v1/status", "1767225600", "st-4", ByteArray(0))
        val s4 = client.get("/v1/status") {
            header(OutswitchServer.HEADER_TIMESTAMP, "1767225600")
            header(OutswitchServer.HEADER_NONCE, "st-4")
            header(OutswitchServer.HEADER_SIGNATURE, s4Sig)
        }
        assertEquals(HttpStatusCode.OK, s4.status)
        val j4 = Json.parseToJsonElement(s4.bodyAsText()).jsonObject
        assertFalse(j4.getValue("device_owner").jsonPrimitive.boolean)
        assertEquals("", j4.getValue("private_dns").jsonPrimitive.content)
        assertEquals(0, j4.getValue("hidden_count").jsonPrimitive.int)
    }

    @Test
    fun `replaying a valid nonce across sync server restart is rejected via AppRuntime nonce cache`() {
        val harness = TestHarness(root = tempFolder.root, initialEpochSeconds = 1767225600L)
        val http = newHttp11Client()
        val ts = "1767225600"
        val nonce = "restart-replay-${System.nanoTime()}"
        val sig = SyncTestFixtures.signRequest(
            SyncTestFixtures.keyASeed(),
            "GET",
            "/v1/status",
            ts,
            nonce,
            ByteArray(0),
        )

        val server1 = AppRuntime.createSyncServer(
            pairedKeyStore = harness.keyStore,
            coordinator = harness.coordinator,
            port = 0,
            host = "127.0.0.1",
            clockEpochSeconds = { harness.epochClock.get() },
        ).start(wait = false)
        try {
            val port1 = runBlocking { server1.engine.resolvedConnectors().first().port }
            val req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port1/v1/status"))
                .timeout(Duration.ofSeconds(5))
                .header(OutswitchServer.HEADER_TIMESTAMP, ts)
                .header(OutswitchServer.HEADER_NONCE, nonce)
                .header(OutswitchServer.HEADER_SIGNATURE, sig)
                .GET()
                .build()
            assertEquals(200, http.send(req, HttpResponse.BodyHandlers.ofString()).statusCode())
        } finally {
            server1.stop(100, 500)
        }

        val server2 = AppRuntime.createSyncServer(
            pairedKeyStore = harness.keyStore,
            coordinator = harness.coordinator,
            port = 0,
            host = "127.0.0.1",
            clockEpochSeconds = { harness.epochClock.get() },
        ).start(wait = false)
        try {
            val port2 = runBlocking { server2.engine.resolvedConnectors().first().port }
            val replayReq = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port2/v1/status"))
                .timeout(Duration.ofSeconds(5))
                .header(OutswitchServer.HEADER_TIMESTAMP, ts)
                .header(OutswitchServer.HEADER_NONCE, nonce)
                .header(OutswitchServer.HEADER_SIGNATURE, sig)
                .GET()
                .build()
            assertEquals(
                "Replayed nonce across SyncService/server restart must be rejected with 401",
                401,
                http.send(replayReq, HttpResponse.BodyHandlers.ofString()).statusCode(),
            )
        } finally {
            server2.stop(100, 500)
        }
    }

    @Test
    fun `explicit policy targets missing from PM inventory are hidden, counted in status, and unhidden when removed`() = testApplication {
        val pmVisible = setOf("com.outswitch", "com.android.chrome")
        val dpmInstalled = mutableSetOf("com.outswitch", "com.android.chrome", "com.nonlaunchable.app")
        val harness = TestHarness(
            root = tempFolder.root,
            initialEpochSeconds = 1767225600L,
            installedPackages = pmVisible,
            dpmInstalledPackages = dpmInstalled,
        )
        application {
            configureOutswitchServer(
                pairedKeyStore = harness.keyStore,
                nonceCache = harness.nonceCache,
                coordinator = harness.coordinator,
                clockEpochSeconds = { harness.epochClock.get() },
            )
        }

        // v1 hides a non-launchable installed package (missing from PM) and an uninstalled package.
        val policyV1 = SyncTestFixtures.exampleConfigJson().replace(
            """"hidden_packages":["com.zhiliaoapp.musically","org.mozilla.firefox","com.brave.browser","com.duckduckgo.mobile.android"]""",
            """"hidden_packages":["com.nonlaunchable.app","com.not.installed"]""",
        )
        val sig1 = SyncTestFixtures.signRequest(
            SyncTestFixtures.keyASeed(),
            "POST",
            "/v1/policy/apply",
            "1767225600",
            "pm-miss-1",
            policyV1.toByteArray(Charsets.UTF_8),
        )
        val apply1 = client.post("/v1/policy/apply") {
            header(OutswitchServer.HEADER_TIMESTAMP, "1767225600")
            header(OutswitchServer.HEADER_NONCE, "pm-miss-1")
            header(OutswitchServer.HEADER_SIGNATURE, sig1)
            setBody(policyV1)
        }
        assertEquals(HttpStatusCode.OK, apply1.status)
        assertTrue(
            "Non-launchable target missing from PM inventory must be hidden via DPM",
            harness.gateway.isApplicationHidden("com.nonlaunchable.app"),
        )
        assertFalse(
            "Uninstalled package must not be marked hidden",
            harness.gateway.isApplicationHidden("com.not.installed"),
        )

        // Status on a fresh coordinator (simulating process restart) must count the hidden non-PM target.
        val restartedCoordinator = PolicyCoordinator(
            policyStore = PolicyStore(File(tempFolder.root, PolicyStore.POLICY_FILE_NAME)),
            pairedKeyStore = harness.keyStore,
            gateway = harness.gateway,
            installedPackagesProvider = InstalledPackagesProvider { pmVisible },
            accessibilityLiveness = { true },
            accessibilityServiceShipped = { true },
            reconciler = PolicyReconciler(harness.gateway, FakeQuarantineDetector()),
        )
        assertEquals(1, restartedCoordinator.readStatus().hiddenCount)

        // v2 removes com.nonlaunchable.app from hidden_packages; reconcile must unhide it even though PM omits it.
        val policyV2 = SyncTestFixtures.exampleConfigJson().replace(
            """"hidden_packages":["com.zhiliaoapp.musically","org.mozilla.firefox","com.brave.browser","com.duckduckgo.mobile.android"]""",
            """"hidden_packages":[]""",
        )
        val apply2 = restartedCoordinator.applyPolicy(policyV2)
        assertTrue(apply2 is ApplyOutcome.Applied)
        assertFalse(
            "Previously hidden target missing from PM inventory must be unhidden when removed from policy",
            harness.gateway.isApplicationHidden("com.nonlaunchable.app"),
        )
        assertEquals(0, restartedCoordinator.readStatus().hiddenCount)
    }

    @Test
    fun `reconcileCurrent unhides previously hidden non-PM target after policy change and restart`() {
        val pmVisible = setOf("com.outswitch", "com.android.chrome")
        val dpmInstalled = mutableSetOf("com.outswitch", "com.android.chrome", "com.nonlaunchable.app")
        val harness = TestHarness(
            root = tempFolder.root,
            installedPackages = pmVisible,
            dpmInstalledPackages = dpmInstalled,
        )
        val policyV1 = SyncTestFixtures.exampleConfigJson().replace(
            """"hidden_packages":["com.zhiliaoapp.musically","org.mozilla.firefox","com.brave.browser","com.duckduckgo.mobile.android"]""",
            """"hidden_packages":["com.nonlaunchable.app"]""",
        )
        assertTrue(harness.coordinator.applyPolicy(policyV1) is ApplyOutcome.Applied)
        assertTrue(harness.gateway.isApplicationHidden("com.nonlaunchable.app"))

        // Simulate v2 persisted on disk while DPM still had com.nonlaunchable.app hidden (e.g. crash before reconcile).
        val policyV2 = SyncTestFixtures.exampleConfigJson().replace(
            """"hidden_packages":["com.zhiliaoapp.musically","org.mozilla.firefox","com.brave.browser","com.duckduckgo.mobile.android"]""",
            """"hidden_packages":[]""",
        )
        harness.policyStore.saveCanonical(policyV2)

        val restartedCoordinator = PolicyCoordinator(
            policyStore = PolicyStore(File(tempFolder.root, PolicyStore.POLICY_FILE_NAME)),
            pairedKeyStore = harness.keyStore,
            gateway = harness.gateway,
            installedPackagesProvider = InstalledPackagesProvider { pmVisible },
            accessibilityLiveness = { true },
            accessibilityServiceShipped = { true },
            reconciler = PolicyReconciler(harness.gateway, FakeQuarantineDetector()),
        )
        restartedCoordinator.reconcileCurrent()
        assertFalse(harness.gateway.isApplicationHidden("com.nonlaunchable.app"))
        assertEquals(0, restartedCoordinator.readStatus().hiddenCount)
    }

    @Test
    fun `status reports accessibility_alive from probe and coordinator passes probe to reconcile`() = testApplication {
        val installed = setOf(
            "com.outswitch",
            "com.android.chrome",
            "com.instagram.android",
            "com.google.android.youtube",
        )
        val harness = TestHarness(
            root = tempFolder.root,
            initialEpochSeconds = 1767225600L,
            installedPackages = installed,
            dpmInstalledPackages = installed.toMutableSet(),
        )
        application {
            configureOutswitchServer(
                pairedKeyStore = harness.keyStore,
                nonceCache = harness.nonceCache,
                coordinator = harness.coordinator,
                clockEpochSeconds = { harness.epochClock.get() },
            )
        }

        harness.accessibilityAlive = false
        val s1Sig = SyncTestFixtures.signRequest(SyncTestFixtures.keyASeed(), "GET", "/v1/status", "1767225600", "a11y-1", ByteArray(0))
        val s1 = client.get("/v1/status") {
            header(OutswitchServer.HEADER_TIMESTAMP, "1767225600")
            header(OutswitchServer.HEADER_NONCE, "a11y-1")
            header(OutswitchServer.HEADER_SIGNATURE, s1Sig)
        }
        assertEquals(HttpStatusCode.OK, s1.status)
        assertFalse(Json.parseToJsonElement(s1.bodyAsText()).jsonObject.getValue("accessibility_alive").jsonPrimitive.boolean)

        val policyJson = SyncTestFixtures.exampleConfigJson()
        val applySig = SyncTestFixtures.signRequest(
            SyncTestFixtures.keyASeed(),
            "POST",
            "/v1/policy/apply",
            "1767225600",
            "a11y-apply",
            policyJson.toByteArray(Charsets.UTF_8),
        )
        val applyResp = client.post("/v1/policy/apply") {
            header(OutswitchServer.HEADER_TIMESTAMP, "1767225600")
            header(OutswitchServer.HEADER_NONCE, "a11y-apply")
            header(OutswitchServer.HEADER_SIGNATURE, applySig)
            setBody(policyJson)
        }
        assertEquals(HttpStatusCode.OK, applyResp.status)
        assertTrue(harness.gateway.isPackageSuspended("com.instagram.android"))
        assertTrue(harness.gateway.isPackageSuspended("com.google.android.youtube"))

        harness.accessibilityAlive = true
        val s2Sig = SyncTestFixtures.signRequest(SyncTestFixtures.keyASeed(), "GET", "/v1/status", "1767225600", "a11y-2", ByteArray(0))
        val s2 = client.get("/v1/status") {
            header(OutswitchServer.HEADER_TIMESTAMP, "1767225600")
            header(OutswitchServer.HEADER_NONCE, "a11y-2")
            header(OutswitchServer.HEADER_SIGNATURE, s2Sig)
        }
        assertEquals(HttpStatusCode.OK, s2.status)
        assertTrue(Json.parseToJsonElement(s2.bodyAsText()).jsonObject.getValue("accessibility_alive").jsonPrimitive.boolean)

        harness.coordinator.reconcileCurrent()
        assertFalse(harness.gateway.isPackageSuspended("com.instagram.android"))
        assertFalse(harness.gateway.isPackageSuspended("com.google.android.youtube"))
    }

    @Test
    fun `default policy leaves guarded apps usable while the APK has no accessibility service`() {
        val installed = setOf("com.outswitch", "com.android.chrome", "com.instagram.android", "com.google.android.youtube")
        val harness = TestHarness(root = tempFolder.root, installedPackages = installed)
        harness.accessibilityAlive = false
        harness.accessibilityServiceShipped = false

        assertTrue(harness.coordinator.applyPolicy(SyncTestFixtures.exampleConfigJson()) is ApplyOutcome.Applied)

        assertEquals(emptySet<String>(), harness.gateway.suspendedPackageSet)
        assertFalse(harness.coordinator.readStatus().accessibilityAlive)
    }

    @Test
    fun `reconcileCurrent finishes a policy whose apply was interrupted after persisting`() {
        val harness = TestHarness(root = tempFolder.root)
        var mutationsLeft = 3
        harness.gateway.onAnyMutator = { check(mutationsLeft-- > 0) { "process died" } }
        assertTrue(runCatching { harness.coordinator.applyPolicy(SyncTestFixtures.exampleConfigJson()) }.isFailure)
        assertEquals(null, harness.gateway.getGlobalPrivateDnsHost())

        harness.gateway.onAnyMutator = null
        harness.coordinator.reconcileCurrent()

        assertEquals("family.adguard-dns.com", harness.gateway.getGlobalPrivateDnsHost())
        assertTrue(harness.gateway.isApplicationHidden("org.mozilla.firefox"))
    }

    @Test
    fun `reconcileCurrent keeps enforced state when the stored policy cannot be read`() {
        val harness = TestHarness(root = tempFolder.root)
        assertTrue(harness.coordinator.applyPolicy(SyncTestFixtures.exampleConfigJson()) is ApplyOutcome.Applied)
        val extra = UserManager.DISALLOW_CONFIG_WIFI
        harness.gateway.addUserRestriction(extra)
        val floorEntry = RestrictionFloor.RESTRICTION_FLOOR.first()
        harness.gateway.clearUserRestriction(floorEntry)

        for (contents in listOf("{", "", """{"meta":{"schema_version":99}}""")) {
            File(tempFolder.root, PolicyStore.POLICY_FILE_NAME).writeText(contents)
            harness.coordinator.reconcileCurrent()

            assertTrue(extra in harness.gateway.getUserRestrictions())
            assertTrue(floorEntry in harness.gateway.getUserRestrictions())
            assertEquals("family.adguard-dns.com", harness.gateway.getGlobalPrivateDnsHost())
            assertTrue(harness.gateway.isApplicationHidden("org.mozilla.firefox"))
            assertEquals("", harness.coordinator.readStatus().policyHash)
        }

        // A readable policy takes over again, including clearing what it does not list.
        assertTrue(harness.coordinator.applyPolicy(SyncTestFixtures.exampleConfigJson()) is ApplyOutcome.Applied)
        assertFalse(extra in harness.gateway.getUserRestrictions())
    }
}
