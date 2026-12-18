package com.outswitch.sync

/**
 * Thread-safe replay cache for Ed25519-authenticated request nonces.
 *
 * Nonces are inserted only after signature verification succeeds, and expired entries
 * older than [ttlMs] are evicted on every insert.
 */
class NonceCache(
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private val lock = Any()
    private val entries = LinkedHashMap<String, Long>()

    fun checkAndInsert(nonce: String): Boolean {
        synchronized(lock) {
            val nowMs = clockMs()
            val iter = entries.entries.iterator()
            while (iter.hasNext()) {
                val entry = iter.next()
                if (nowMs - entry.value > ttlMs) {
                    iter.remove()
                } else {
                    break
                }
            }
            if (entries.containsKey(nonce)) {
                return false
            }
            entries[nonce] = nowMs
            return true
        }
    }

    fun size(): Int = synchronized(lock) { entries.size }

    companion object {
        const val DEFAULT_TTL_MS = 120_000L
    }
}
