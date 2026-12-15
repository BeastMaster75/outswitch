package com.outswitch.dpm

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Base64

sealed interface PairResult {
    data object Accepted : PairResult
    data class Refused(val reason: RefusalReason) : PairResult
}

enum class RefusalReason(val message: String) {
    MISSING_KEY("missing pubkey"),
    INVALID_BASE64("invalid base64"),
    INVALID_LENGTH("invalid key length (expected 32 bytes)"),
    ALREADY_PAIRED("a key is already paired"),
}

class PairedKeyStore(private val keyFile: File) {
    fun isPaired(): Boolean = readKey() != null

    fun readKey(): ByteArray? {
        synchronized(storeLock) {
            if (!keyFile.isFile) return null
            val bytes = keyFile.readBytes()
            return if (bytes.size == KEY_BYTES) bytes else null
        }
    }

    fun pairBase64(pubkeyB64: String?): PairResult {
        val trimmed = pubkeyB64?.trim()
        if (trimmed.isNullOrEmpty()) {
            return PairResult.Refused(RefusalReason.MISSING_KEY)
        }
        // Standard Base64 requires 4-char padded blocks; java.util.Base64 accepts unpadded input by default.
        if (trimmed.length % 4 != 0) {
            return PairResult.Refused(RefusalReason.INVALID_BASE64)
        }
        val decoded = try {
            Base64.getDecoder().decode(trimmed)
        } catch (_: IllegalArgumentException) {
            return PairResult.Refused(RefusalReason.INVALID_BASE64)
        }
        return pair(decoded)
    }

    fun pair(publicKey: ByteArray): PairResult {
        if (publicKey.size != KEY_BYTES) {
            return PairResult.Refused(RefusalReason.INVALID_LENGTH)
        }
        synchronized(storeLock) {
            if (keyFile.exists()) {
                return PairResult.Refused(RefusalReason.ALREADY_PAIRED)
            }
            val parent = keyFile.parentFile ?: error("Key file has no parent directory: $keyFile")
            parent.mkdirs()
            val tempFile = File.createTempFile("paired_pubkey.", ".tmp", parent)
            try {
                FileOutputStream(tempFile).use { out ->
                    out.write(publicKey)
                    out.fd.sync()
                }
                setOwnerOnlyPermissions(tempFile)
                try {
                    Files.move(
                        tempFile.toPath(),
                        keyFile.toPath(),
                        StandardCopyOption.ATOMIC_MOVE,
                    )
                } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                    Files.move(tempFile.toPath(), keyFile.toPath())
                }
                setOwnerOnlyPermissions(keyFile)
            } finally {
                if (tempFile.exists()) {
                    tempFile.delete()
                }
            }
            return PairResult.Accepted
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
        const val KEY_BYTES = 32
        const val KEY_FILE_NAME = "paired_pubkey.bin"
        private val storeLock = Any()

        fun forFilesDir(filesDir: File): PairedKeyStore =
            PairedKeyStore(File(filesDir, KEY_FILE_NAME))
    }
}
