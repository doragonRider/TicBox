package dev.ticbox.companion

import android.app.Activity
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialInterruptedException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import dev.ticbox.companion.ui.PhoneVerification
import java.io.File
import java.io.IOException
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import java.util.UUID
import javax.crypto.KeyGenerator
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class GoogleIdentityTest {
    private val now = 1800000000L
    private val clock = Clock.fixed(Instant.ofEpochSecond(now), ZoneOffset.UTC)
    private val signing =
        KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    private fun encode(bytes: ByteArray) =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    private fun keys(kid: String = "test"): GoogleKeySet {
        val key = signing.public as RSAPublicKey
        val n = encode(key.modulus.toByteArray().copyOfRange(1, 257))
        return GoogleKeySet(
            """{"keys":[{"kty":"RSA","use":"sig","kid":"$kid","alg":"RS256","n":"$n","e":"AQAB"}]}""",
            3600,
        )
    }

    private val verifier = GoogleIdentityVerifier(clock) { keys() }

    @Test
    fun explicitLoginUsesOnlyTheGoogleButtonOptionWithTheWebAudienceAndNonce() {
        val nonce = newGoogleNonce()
        val request = googleSignInRequest(nonce)
        val option = assertIs<GetSignInWithGoogleOption>(request.credentialOptions.single())
        assertEquals(
            GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_SIWG_CREDENTIAL,
            option.candidateQueryData.getString(
                GoogleIdTokenCredential.BUNDLE_KEY_GOOGLE_ID_TOKEN_SUBTYPE
            ),
        )
        val sent = GetSignInWithGoogleOption.createFrom(option.requestData)
        assertEquals(WEB_CLIENT, sent.serverClientId)
        assertEquals(nonce, sent.nonce)
        assertNull(sent.hostedDomainFilter)
    }

    private fun issue(
        nonce: String,
        kid: String = "test",
        edit: JSONObject.() -> Unit = {},
    ): String {
        val header = encode("""{"alg":"RS256","kid":"$kid","typ":"JWT"}""".encodeToByteArray())
        val payload =
            JSONObject()
                .put("iss", "https://accounts.google.com")
                .put("azp", ANDROID_CLIENT)
                .put("aud", WEB_CLIENT)
                .put("iat", now - 2)
                .put("exp", now + 3600)
                .put("nonce", nonce)
                .put("email_verified", true)
                .put("sub", "sample-12345")
                .put("email", "reader@example.org")
                .apply(edit)
        val message = header + "." + encode(payload.toString().encodeToByteArray())
        val signature =
            Signature.getInstance("SHA256withRSA").run {
                initSign(signing.private)
                update(message.encodeToByteArray())
                sign()
            }
        return message + "." + encode(signature)
    }

    @Test
    fun validIdentityAndRotatedKeys() {
        val nonce = newGoogleNonce()
        var fetches = 0
        val rotating =
            GoogleIdentityVerifier(clock) { keys(if (++fetches == 1) "test" else "next") }
        assertEquals("sample-12345", rotating.verify(issue(nonce), nonce).subject)
        assertEquals(
            "reader@example.org",
            rotating
                .verify(
                    issue(nonce) {
                        put("iss", "accounts.google.com")
                        remove("azp")
                    },
                    nonce,
                )
                .email,
        )
        assertEquals(1, fetches)
        rotating.verify(issue(nonce, "next"), nonce)
        assertEquals(2, fetches)
    }

    @Test
    fun rejectsInvalidSignatureReplaysAndInvalidClaims() {
        val nonce = newGoogleNonce()
        val good = issue(nonce)
        val other = newGoogleNonce()
        assertNotEquals(nonce, other)
        assertFails { verifier.verify(good, other) }
        assertFails {
            verifier.verify(
                good.substringBeforeLast('.') + "." + issue(other).substringAfterLast('.'),
                nonce,
            )
        }
        fun reject(edit: JSONObject.() -> Unit) {
            assertFails { verifier.verify(issue(nonce, edit = edit), nonce) }
        }
        reject { put("aud", ANDROID_CLIENT) }
        reject { put("azp", "another-client") }
        reject { put("iss", "https://other.example.org") }
        reject { put("exp", now - 1) }
        reject { put("iat", now + 300) }
        reject { put("iat", now - 901) }
        reject { remove("sub") }
        reject { remove("nonce") }
        reject { put("email_verified", false) }
    }

    private val dir =
        File(RuntimeEnvironment.getApplication().cacheDir, UUID.randomUUID().toString())
    private val secret = KeyGenerator.getInstance("AES").generateKey()
    private val store = GoogleIdentityStore(dir) { secret }

    private fun service(
        fetch: GoogleIdentityVerifier = verifier,
        request: suspend (String) -> String,
    ) =
        AndroidGoogleIdentity(
            Robolectric.buildActivity(Activity::class.java).get(),
            store,
            fetch,
            request,
        )

    @Test
    fun optInEncryptsOnlyTheAccountAndForgetWorksAfterCorruption() = runBlocking {
        val service = service { issue(it) }
        assertIs<PhoneVerification.Verified>(service.verify(false))
        assertFalse(dir.exists())
        assertTrue(assertIs<PhoneVerification.Verified>(service.verify(true)).saved)
        val raw = dir.listFiles()!!.single()
        val bytes = raw.readBytes()
        assertTrue(bytes.size < 128)
        assertFalse("reader" in bytes.decodeToString() || "sample" in bytes.decodeToString())
        assertEquals("sample-12345", GoogleIdentityStore(dir) { secret }.load()?.subject)
        assertEquals(now * 1000, service.saved()?.verifiedAtMillis)
        bytes[15] = (bytes[15].toInt() xor 1).toByte()
        raw.writeBytes(bytes)
        assertFails { service.saved() }
        service.forget()
        assertNull(service.saved())
    }

    @Test
    fun onlyExplicitOptInReplacesThePreviousRecord() = runBlocking {
        val first = service { issue(it) }
        val second = service {
            issue(it) {
                put("email", "next@example.org")
                put("sub", "second-account")
            }
        }
        first.verify(true)
        second.verify(false)
        assertEquals("reader@example.org", second.saved()?.email)
        second.verify(true)
        assertEquals("next@example.org", first.saved()?.email)
        assertEquals("second-account", store.load()?.subject)
        second.forget()
        assertNull(first.saved())
    }

    @Test
    fun onlyFreshTransferLoginForPersonalGmailCanMatch() = runBlocking {
        val gmail = service { issue(it) { put("email", "reader@gmail.com") } }
        assertNull(assertIs<PhoneVerification.Verified>(gmail.verify(true)).watchAccount)
        val other = service { issue(it) }
        assertNull(assertIs<PhoneVerification.Verified>(other.verify(false, true)).watchAccount)
        val proof = assertIs<PhoneVerification.Verified>(gmail.verify(false, true)).watchAccount!!
        assertTrue(proof.claim())
        assertFalse(proof.claim())
        assertFalse(proof.matches("wrong", "reader@gmail.com"))
        assertTrue(proof.matches("sample-12345", "reader@gmail.com"))
        proof.clear()
        assertFalse(proof.matches("sample-12345", "reader@gmail.com"))
    }

    @Test
    fun noCredentialPreservesTheStoredAccountAndDoesNotRetrySilently() = runBlocking {
        service { issue(it) }.verify(true)
        var attempts = 0
        val unavailable = service {
            attempts++
            throw NoCredentialException()
        }
        assertEquals(PhoneVerification.Failure.NoCredential, unavailable.verify(true, true))
        assertEquals(1, attempts)
        assertEquals("reader@example.org", unavailable.saved()?.email)
    }

    @Test
    fun timeoutAndInterruptionAreDistinctFromPickerCancellation() = runTest {
        val waiting = service { kotlinx.coroutines.awaitCancellation() }
        assertEquals(PhoneVerification.Failure.TimedOut, waiting.verify(true))
        val interrupted = service { throw GetCredentialInterruptedException() }
        assertEquals(PhoneVerification.Failure.Interrupted, interrupted.verify(true))
        val stopped = service { throw kotlinx.coroutines.CancellationException() }
        assertEquals(PhoneVerification.Failure.Interrupted, stopped.verify(true))
        assertFalse(dir.exists())
    }

    @Test
    fun cancelledFailedAndInterruptedAttemptsNeverWrite() = runBlocking {
        val cancelled = service { throw GetCredentialCancellationException() }
        assertEquals(PhoneVerification.Failure.Cancelled, cancelled.verify(true))
        val offline = service(GoogleIdentityVerifier(clock) { throw IOException() }) { issue(it) }
        assertEquals(PhoneVerification.Failure.Network, offline.verify(true))
        assertEquals(PhoneVerification.Failure.Invalid, service { issue("wrong") }.verify(true))
        val started = CompletableDeferred<Unit>()
        val waiting = service {
            started.complete(Unit)
            kotlinx.coroutines.awaitCancellation()
        }
        val task = launch { waiting.verify(true) }
        started.await()
        task.cancelAndJoin()
        assertFalse(dir.exists())
    }
}
