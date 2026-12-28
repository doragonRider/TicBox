package dev.ticbox.companion

import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.jwt.JwkSetConverter
import com.google.crypto.tink.jwt.JwtPublicKeyVerify
import com.google.crypto.tink.jwt.JwtSignatureConfig
import com.google.crypto.tink.jwt.JwtValidator
import java.io.IOException
import java.net.URL
import java.security.SecureRandom
import java.time.Clock
import java.util.Base64
import javax.net.ssl.HttpsURLConnection
import org.json.JSONObject

// Public identifiers for the release package and the ID token audience, respectively.
internal const val ANDROID_CLIENT =
    "1007869089623-op6sn3esjqmo7p66enktd0jrhc4fai5l.apps.googleusercontent.com"
internal const val WEB_CLIENT =
    "1007869089623-eou45ieqfeqq4m1akg5l1pb2k2qi6a5h.apps.googleusercontent.com"

internal class GoogleIdentity(val email: String, val subject: String, val verifiedAtMillis: Long)

internal fun newGoogleNonce(): String =
    Base64.getUrlEncoder()
        .withoutPadding()
        .encodeToString(ByteArray(32).also(SecureRandom()::nextBytes))

/** Public keys only. Never send the token, account or nonce to the key endpoint. */
internal class GoogleKeySet(val json: String, val ttlSeconds: Long)

private fun downloadGoogleKeys(): GoogleKeySet {
    val connection =
        URL("https://www.googleapis.com/oauth2/v3/certs").openConnection() as HttpsURLConnection
    try {
        connection.connectTimeout = 6000
        connection.readTimeout = 6000
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        if (connection.responseCode != 200) throw IOException()
        val cache = connection.getHeaderField("Cache-Control").orEmpty()
        val age = connection.getHeaderField("Age")?.toLongOrNull()?.coerceAtLeast(0) ?: 0
        val ttl = Regex("""\bmax-age=(\d+)""").find(cache)?.groupValues?.get(1)?.toLongOrNull() ?: 0
        val bytes = connection.inputStream.use { it.readNBytes(65537) }
        if (bytes.size > 65536) throw IOException()
        return GoogleKeySet(
            bytes.decodeToString(),
            if ("no-store" in cache || "no-cache" in cache) 0 else ttl - age,
        )
    } finally {
        connection.disconnect()
    }
}

internal class GoogleIdentityVerifier(
    private val clock: Clock = Clock.systemUTC(),
    private val fetch: () -> GoogleKeySet = ::downloadGoogleKeys,
) {
    private class Keys(val ids: Set<String>, val verifier: JwtPublicKeyVerify, val expiresAt: Long)

    private var cached: Keys? = null

    @Synchronized
    private fun keys(id: String): JwtPublicKeyVerify {
        val now = clock.instant().epochSecond
        cached
            ?.takeIf { now < it.expiresAt && id in it.ids }
            ?.let {
                return it.verifier
            }
        val source = fetch()
        val list = JSONObject(source.json).getJSONArray("keys")
        val ids =
            (0 until list.length())
                .map { index ->
                    val key = list.getJSONObject(index)
                    require(
                        key.getString("alg") == "RS256" &&
                            key.getString("kty") == "RSA" &&
                            key.getString("use") == "sig"
                    )
                    key.getString("kid")
                }
                .toSet()
        require(id in ids)
        JwtSignatureConfig.register()
        val verifier =
            JwkSetConverter.toPublicKeysetHandle(source.json)
                .getPrimitive(RegistryConfiguration.get(), JwtPublicKeyVerify::class.java)
        cached = Keys(ids, verifier, now + source.ttlSeconds.coerceIn(0, 86400))
        return verifier
    }

    fun verify(token: String, nonce: String): GoogleIdentity {
        require(token.length in 1..16384 && nonce.isNotBlank())
        // Untrusted header only selects a cached key set. No token-controlled URLs.
        val header =
            JSONObject(Base64.getUrlDecoder().decode(token.substringBefore('.')).decodeToString())
        require(header.getString("alg") == "RS256")
        val validator =
            JwtValidator.newBuilder()
                .setClock(clock)
                .ignoreTypeHeader()
                .ignoreIssuer()
                .expectAudience(WEB_CLIENT)
                .expectIssuedInThePast()
                .build()
        val jwt = keys(header.getString("kid")).verifyAndDecode(token, validator)
        require(jwt.issuer in setOf("https://accounts.google.com", "accounts.google.com"))
        require(jwt.audiences == listOf(WEB_CLIENT))
        if ("azp" in jwt.customClaimNames()) {
            require(jwt.getStringClaim("azp") in setOf(ANDROID_CLIENT, WEB_CLIENT))
        }
        require(jwt.issuedAt >= clock.instant().minusSeconds(600))
        require(jwt.getStringClaim("nonce") == nonce && jwt.getBooleanClaim("email_verified"))
        val email = jwt.getStringClaim("email")
        val sub = jwt.subject
        require(
            sub.isNotBlank() &&
                sub.length <= 255 &&
                email.length <= 320 &&
                '@' in email &&
                email.none { it.isISOControl() }
        )
        return GoogleIdentity(email, sub, clock.millis())
    }
}
