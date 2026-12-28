package dev.ticbox.companion.ui

/** Only display data crosses into Compose. A saved account cannot authorize any operation. */
class PhoneAccount(val email: String, val verifiedAtMillis: Long)

interface PhoneGoogleIdentity {
    suspend fun saved(): PhoneAccount?

    suspend fun verify(rememberAccount: Boolean): PhoneVerification

    suspend fun forget()
}

sealed interface PhoneVerification {
    class Verified(val account: PhoneAccount, val saved: Boolean) : PhoneVerification

    enum class Failure : PhoneVerification {
        Cancelled,
        NoAccount,
        Provider,
        Network,
        Invalid,
        Save,
    }
}
