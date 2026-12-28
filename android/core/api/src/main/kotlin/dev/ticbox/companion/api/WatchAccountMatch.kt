package dev.ticbox.companion.api

/**
 * Single-use comparison for one explicit watch transfer. Only created from a fresh, locally
 * verified Google login. No accessors, serialisation, bearer tokens or printable identifiers.
 * A saved profile is deliberately ineligible.
 */
class WatchAccountMatch(
    subject: String,
    email: String,
    private val monotonicMillis: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private val issuedAt = monotonicMillis()
    private var claimed = false
    private var id: String? = subject
    private var address: String? = email

    init {
        require(subject.isNotBlank() && email.endsWith("@gmail.com") && email.indexOf('@') > 0)
    }

    @Synchronized fun isFresh() = id != null && monotonicMillis() - issuedAt in 0 until LIFETIME_MILLIS

    @Synchronized fun claim(): Boolean {
        if (claimed || !isFresh()) return false
        claimed = true
        return true
    }

    @Synchronized fun matches(accountId: String?, accountName: String?): Boolean =
        claimed && isFresh() && id == accountId && address == accountName

    @Synchronized fun clear() {
        id = null
        address = null
    }

    companion object { const val LIFETIME_MILLIS = 300_000L }
}
