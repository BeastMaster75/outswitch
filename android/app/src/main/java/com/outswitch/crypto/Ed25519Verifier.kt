package com.outswitch.crypto

import com.google.crypto.tink.subtle.Ed25519Verify
import java.security.GeneralSecurityException

class Ed25519Verifier(publicKey: ByteArray) {
    private val verifier: Ed25519Verify

    init {
        require(publicKey.size == PUBLIC_KEY_BYTES) {
            "Ed25519 public key must be $PUBLIC_KEY_BYTES bytes"
        }
        verifier = Ed25519Verify(publicKey.copyOf())
    }

    fun verify(message: ByteArray, signature: ByteArray): Boolean {
        if (signature.size != SIGNATURE_BYTES) return false
        return try {
            verifier.verify(signature, message)
            true
        } catch (_: GeneralSecurityException) {
            false
        }
    }

    companion object {
        const val PUBLIC_KEY_BYTES = 32
        const val SIGNATURE_BYTES = 64
    }
}
