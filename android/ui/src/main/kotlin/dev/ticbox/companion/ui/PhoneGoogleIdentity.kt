package dev.ticbox.companion.ui

import dev.ticbox.companion.api.WatchAccountMatch

/** A saved display record cannot authorize any operation. */
class PhoneAccount(val email: String, val verifiedAtMillis: Long)

interface PhoneGoogleIdentity {
    suspend fun saved(): PhoneAccount?

    suspend fun verify(rememberAccount: Boolean, forTransfer: Boolean = false): PhoneVerification

    suspend fun forget()
}

sealed interface PhoneVerification {
    class Verified(
        val account: PhoneAccount,
        val saved: Boolean,
        val watchAccount: WatchAccountMatch? = null,
    ) : PhoneVerification

    enum class Failure : PhoneVerification {
        Cancelled,
        TimedOut,
        Interrupted,
        NoCredential,
        Provider,
        Network,
        Invalid,
        Save,
    }
}
