package dev.ticbox.companion

import android.app.Activity
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialInterruptedException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import dev.ticbox.companion.api.WatchAccountMatch
import dev.ticbox.companion.ui.PhoneAccount
import dev.ticbox.companion.ui.PhoneGoogleIdentity
import dev.ticbox.companion.ui.PhoneVerification
import dev.ticbox.companion.ui.PhoneVerification.Failure
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private fun GoogleIdentity.display() = PhoneAccount(email, verifiedAtMillis)

// Both entry points are explicit taps. The bottom sheet can be suppressed by account settings.
internal fun googleSignInRequest(nonce: String): GetCredentialRequest =
    GetCredentialRequest.Builder()
        .addCredentialOption(GetSignInWithGoogleOption.Builder(WEB_CLIENT).setNonce(nonce).build())
        .build()

internal class AndroidGoogleIdentity(
    activity: Activity,
    private val store: GoogleIdentityStore = GoogleIdentityStore(activity.noBackupFilesDir),
    private val verifier: GoogleIdentityVerifier = GoogleIdentityVerifier(),
    private val requestToken: suspend (String) -> String = { nonce ->
        val request = googleSignInRequest(nonce)
        val credential =
            CredentialManager.create(activity).getCredential(activity, request).credential
        require(
            credential is CustomCredential &&
                credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
        )
        GoogleIdTokenCredential.createFrom(credential.data).idToken
    },
) : PhoneGoogleIdentity {
    override suspend fun saved() = withContext(Dispatchers.IO) { store.load()?.display() }

    override suspend fun forget() = withContext(Dispatchers.IO) { store.forget() }

    override suspend fun verify(rememberAccount: Boolean, forTransfer: Boolean): PhoneVerification {
        val nonce = newGoogleNonce()
        val token =
            try {
                withTimeoutOrNull(120_000) { requestToken(nonce) } ?: return Failure.TimedOut
            } catch (_: CancellationException) {
                // Preserve structured cancellation when the page was closed.
                currentCoroutineContext().ensureActive()
                return Failure.Interrupted
            } catch (_: GetCredentialCancellationException) {
                // Android also reports this when authorization could not be completed.
                return Failure.Cancelled
            } catch (_: GetCredentialInterruptedException) {
                return Failure.Interrupted
            } catch (_: NoCredentialException) {
                return Failure.NoCredential
            } catch (_: Exception) {
                return Failure.Provider
            }
        return withContext(Dispatchers.IO) {
            val identity =
                try {
                    verifier.verify(token, nonce)
                } catch (_: IOException) {
                    return@withContext Failure.Network
                } catch (_: Exception) {
                    return@withContext Failure.Invalid
                }
            ensureActive()
            if (rememberAccount) {
                try {
                    store.save(identity)
                } catch (_: Exception) {
                    return@withContext Failure.Save
                }
            }
            val match =
                if (
                    forTransfer &&
                        identity.email.endsWith("@gmail.com") &&
                        identity.email.indexOf('@') > 0 &&
                        identity.email.count { it == '@' } == 1
                ) {
                    WatchAccountMatch(
                        identity.subject,
                        identity.email,
                        android.os.SystemClock::elapsedRealtime,
                    )
                } else null
            PhoneVerification.Verified(identity.display(), rememberAccount, match)
        }
    }
}
