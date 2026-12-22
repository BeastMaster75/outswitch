package com.outswitch.crypto

object RequestSignature {
    fun buildSignedMessage(
        method: String,
        path: String,
        timestamp: String,
        nonce: String,
        body: ByteArray,
    ): String {
        val bodyHash = Hashing.sha256Hex(body)
        return "$method\n$path\n$timestamp\n$nonce\n$bodyHash"
    }
}
