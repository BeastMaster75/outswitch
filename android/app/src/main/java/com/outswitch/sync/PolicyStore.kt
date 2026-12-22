package com.outswitch.sync

import com.outswitch.crypto.Hashing
import com.outswitch.policy.Policy
import com.outswitch.policy.PolicyParseResult
import com.outswitch.policy.PolicyValidator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

data class StoredPolicy(
    val policy: Policy,
    val canonicalJson: String,
    val policyHash: String,
)

class PolicyStore(private val policyFile: File) {
    private val storeLock = Any()

    private val trackedTargetsFile: File
        get() = File(
            policyFile.parentFile ?: error("Policy file has no parent directory: $policyFile"),
            TRACKED_TARGETS_FILE_NAME,
        )

    /** True even when [load] returns null because the stored policy cannot be read. */
    fun hasStoredPolicy(): Boolean = policyFile.exists()

    /** Null when nothing is stored, or when it cannot be read or parsed; see [hasStoredPolicy]. */
    fun load(): StoredPolicy? {
        synchronized(storeLock) {
            if (!policyFile.isFile) return null
            val raw = try {
                policyFile.readText(Charsets.UTF_8)
            } catch (_: IOException) {
                return null
            }
            val parsed = PolicyValidator.parseAndValidate(raw, capUrlLists = false)
            if (parsed !is PolicyParseResult.Valid) return null
            val hash = Hashing.sha256Hex(raw.toByteArray(Charsets.UTF_8))
            return StoredPolicy(
                policy = parsed.policy,
                canonicalJson = raw,
                policyHash = hash,
            )
        }
    }

    fun saveCanonical(canonicalJson: String): String {
        val bytes = canonicalJson.toByteArray(Charsets.UTF_8)
        val policyHash = Hashing.sha256Hex(bytes)
        synchronized(storeLock) {
            writeAtomically(policyFile, bytes, "active_policy.")
        }
        return policyHash
    }

    fun loadTrackedHiddenTargets(): Set<String> {
        synchronized(storeLock) {
            val file = trackedTargetsFile
            if (!file.isFile) return emptySet()
            return try {
                val raw = file.readText(Charsets.UTF_8)
                Json.parseToJsonElement(raw).jsonArray
                    .mapTo(mutableSetOf()) { it.jsonPrimitive.content }
            } catch (_: Exception) {
                emptySet()
            }
        }
    }

    fun saveTrackedHiddenTargets(targets: Set<String>) {
        val json = JsonArray(targets.sorted().map(::JsonPrimitive)).toString()
        synchronized(storeLock) {
            writeAtomically(trackedTargetsFile, json.toByteArray(Charsets.UTF_8), "tracked_targets.")
        }
    }

    private fun writeAtomically(target: File, bytes: ByteArray, tempPrefix: String) {
        val parent = target.parentFile ?: error("Target file has no parent directory: $target")
        parent.mkdirs()
        val tempFile = File.createTempFile(tempPrefix, ".tmp", parent)
        try {
            FileOutputStream(tempFile).use { out ->
                out.write(bytes)
                out.fd.sync()
            }
            setOwnerOnlyPermissions(tempFile)
            Files.move(
                tempFile.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
            setOwnerOnlyPermissions(target)
        } finally {
            if (tempFile.exists()) {
                tempFile.delete()
            }
        }
    }

    private fun setOwnerOnlyPermissions(file: File) {
        file.setReadable(false, false)
        file.setReadable(true, true)
        file.setWritable(false, false)
        file.setWritable(true, true)
        file.setExecutable(false, false)
    }

    companion object {
        const val POLICY_FILE_NAME = "active_policy.json"
        const val TRACKED_TARGETS_FILE_NAME = "tracked_hidden_targets.json"

        fun forFilesDir(filesDir: File): PolicyStore =
            PolicyStore(File(filesDir, POLICY_FILE_NAME))
    }
}
