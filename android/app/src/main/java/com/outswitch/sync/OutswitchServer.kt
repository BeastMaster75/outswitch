package com.outswitch.sync

import com.outswitch.crypto.Ed25519Verifier
import com.outswitch.crypto.RequestSignature
import com.outswitch.dpm.PairedKeyStore
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.install
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.util.AttributeKey
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.time.Instant
import java.util.Base64

object OutswitchServer {
    const val DEFAULT_PORT = 8443
    const val MAX_BODY_BYTES = 64 * 1024
    const val MAX_TIMESTAMP_SKEW_SECONDS = 60L

    const val HEADER_TIMESTAMP = "X-Outswitch-Timestamp"
    const val HEADER_NONCE = "X-Outswitch-Nonce"
    const val HEADER_SIGNATURE = "X-Outswitch-Signature"
}

private val RawBodyAttributeKey = AttributeKey<ByteArray>("outswitch.rawBody")

private class OutswitchAuthConfig {
    lateinit var pairedKeyStore: PairedKeyStore
    lateinit var nonceCache: NonceCache
    var clockEpochSeconds: () -> Long = { Instant.now().epochSecond }
    var onAuthenticatedRequest: () -> Unit = {}
}

/**
 * Enforces the fixed check order on every request:
 * 64 KiB body cap (413) -> timestamp skew (401) -> Ed25519 verify (401) -> atomic nonce check-and-insert (401).
 */
private val OutswitchAuthPlugin = createApplicationPlugin("OutswitchAuth", ::OutswitchAuthConfig) {
    val pairedKeyStore = pluginConfig.pairedKeyStore
    val nonceCache = pluginConfig.nonceCache
    val clockEpochSeconds = pluginConfig.clockEpochSeconds
    val onAuthenticatedRequest = pluginConfig.onAuthenticatedRequest

    onCall { call ->
        val declaredLength = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
        if (declaredLength != null && declaredLength > OutswitchServer.MAX_BODY_BYTES) {
            call.respondText(
                "request body exceeds ${OutswitchServer.MAX_BODY_BYTES} bytes",
                ContentType.Text.Plain,
                HttpStatusCode.PayloadTooLarge,
            )
            return@onCall
        }

        val bodyBytes = readBoundedBody(call.receiveChannel(), OutswitchServer.MAX_BODY_BYTES)
        if (bodyBytes == null) {
            call.respondText(
                "request body exceeds ${OutswitchServer.MAX_BODY_BYTES} bytes",
                ContentType.Text.Plain,
                HttpStatusCode.PayloadTooLarge,
            )
            return@onCall
        }

        val tsHeader = call.request.headers[OutswitchServer.HEADER_TIMESTAMP]
        val ts = tsHeader?.toLongOrNull()
        val nowSec = clockEpochSeconds()
        if (tsHeader == null ||
            ts == null ||
            ts < nowSec - OutswitchServer.MAX_TIMESTAMP_SKEW_SECONDS ||
            ts > nowSec + OutswitchServer.MAX_TIMESTAMP_SKEW_SECONDS
        ) {
            call.respondText("unauthorized", ContentType.Text.Plain, HttpStatusCode.Unauthorized)
            return@onCall
        }

        val nonce = call.request.headers[OutswitchServer.HEADER_NONCE]
        val sigB64 = call.request.headers[OutswitchServer.HEADER_SIGNATURE]
        if (nonce.isNullOrEmpty() || sigB64.isNullOrEmpty() || nonce.contains('\n') || nonce.contains('\r')) {
            call.respondText("unauthorized", ContentType.Text.Plain, HttpStatusCode.Unauthorized)
            return@onCall
        }

        val publicKey = pairedKeyStore.readKey()
        val signature = decodeStrictStandardBase64(sigB64)
        if (publicKey == null || signature == null) {
            call.respondText("unauthorized", ContentType.Text.Plain, HttpStatusCode.Unauthorized)
            return@onCall
        }

        val signedMessage = RequestSignature.buildSignedMessage(
            method = call.request.httpMethod.value,
            path = call.request.path(),
            timestamp = tsHeader,
            nonce = nonce,
            body = bodyBytes,
        )
        if (!Ed25519Verifier(publicKey).verify(signedMessage.toByteArray(Charsets.UTF_8), signature)) {
            call.respondText("unauthorized", ContentType.Text.Plain, HttpStatusCode.Unauthorized)
            return@onCall
        }

        if (!nonceCache.checkAndInsert(nonce)) {
            call.respondText("unauthorized", ContentType.Text.Plain, HttpStatusCode.Unauthorized)
            return@onCall
        }

        onAuthenticatedRequest()
        call.attributes.put(RawBodyAttributeKey, bodyBytes)
    }
}

fun Application.configureOutswitchServer(
    pairedKeyStore: PairedKeyStore,
    nonceCache: NonceCache,
    coordinator: PolicyCoordinator,
    clockEpochSeconds: () -> Long = { Instant.now().epochSecond },
    onAuthenticatedRequest: () -> Unit = {},
) {
    install(OutswitchAuthPlugin) {
        this.pairedKeyStore = pairedKeyStore
        this.nonceCache = nonceCache
        this.clockEpochSeconds = clockEpochSeconds
        this.onAuthenticatedRequest = onAuthenticatedRequest
    }

    routing {
        get("/v1/status") {
            val status = coordinator.readStatus()
            val json = buildJsonObject {
                put("schema_version", status.schemaVersion)
                put("device_owner", status.deviceOwner)
                put("policy_hash", status.policyHash)
                put("private_dns", status.privateDns)
                put("hidden_count", status.hiddenCount)
                put("accessibility_alive", status.accessibilityAlive)
            }.toString()
            call.respondText(json, ContentType.Application.Json, HttpStatusCode.OK)
        }

        post("/v1/policy/apply") {
            val rawJson = call.receivePolicyJsonOrRespond422() ?: return@post

            when (val outcome = coordinator.applyPolicy(rawJson)) {
                is ApplyOutcome.Invalid -> call.respondValidationError(outcome.error, outcome.field)
                is ApplyOutcome.Applied -> {
                    val ok = buildJsonObject {
                        put("policy_hash", outcome.policyHash)
                    }.toString()
                    call.respondText(ok, ContentType.Application.Json, HttpStatusCode.OK)
                }
            }
        }

        post("/v1/policy/diff") {
            val rawJson = call.receivePolicyJsonOrRespond422() ?: return@post

            when (val outcome = coordinator.diffPolicy(rawJson)) {
                is DiffOutcome.Invalid -> call.respondValidationError(outcome.error, outcome.field)
                is DiffOutcome.Classified -> {
                    val ok = buildJsonObject {
                        put("classification", outcome.result.classification.name)
                        putJsonArray("weakened_fields") {
                            outcome.result.weakenedFields.forEach(::add)
                        }
                    }.toString()
                    call.respondText(ok, ContentType.Application.Json, HttpStatusCode.OK)
                }
            }
        }
    }
}

private suspend fun ApplicationCall.receivePolicyJsonOrRespond422(): String? {
    val rawBytes = attributes[RawBodyAttributeKey]
    val rawJson = decodeStrictUtf8(rawBytes)
    if (rawJson == null) {
        respondValidationError("invalid_json", "")
        return null
    }
    return rawJson
}

private suspend fun ApplicationCall.respondValidationError(error: String, field: String) {
    val err = buildJsonObject {
        put("error", error)
        put("field", field)
    }.toString()
    respondText(err, ContentType.Application.Json, HttpStatusCode.UnprocessableEntity)
}

private suspend fun readBoundedBody(channel: ByteReadChannel, maxBytes: Int): ByteArray? {
    val out = ByteArrayOutputStream()
    val chunk = ByteArray(8192)
    var total = 0
    while (true) {
        val toRead = minOf(chunk.size, (maxBytes + 1) - total)
        val read = channel.readAvailable(chunk, 0, toRead)
        if (read < 0) break
        if (read == 0) continue
        total += read
        if (total > maxBytes) {
            return null
        }
        out.write(chunk, 0, read)
    }
    return out.toByteArray()
}

private fun decodeStrictStandardBase64(value: String): ByteArray? {
    if (value.length % 4 != 0) return null
    return try {
        Base64.getDecoder().decode(value)
    } catch (_: IllegalArgumentException) {
        null
    }
}

private fun decodeStrictUtf8(bytes: ByteArray): String? = try {
    Charsets.UTF_8
        .newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes))
        .toString()
} catch (_: CharacterCodingException) {
    null
}
