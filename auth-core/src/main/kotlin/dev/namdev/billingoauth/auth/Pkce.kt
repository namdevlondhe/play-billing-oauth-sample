package dev.namdev.billingoauth.auth

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Proof Key for Code Exchange (RFC 7636). The app keeps [verifier] and sends only its SHA-256 [challenge] with the
 * authorization request, so an app that intercepts the redirect cannot exchange the code: it never saw the verifier.
 */
class Pkce private constructor(val verifier: String) {

    val challenge: String =
        base64Url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
    val method: String = "S256"

    companion object {
        private const val VERIFIER_BYTES = 32
        private val Allowed = Regex("""[A-Za-z0-9\-._~]{43,128}""")

        /** 32 random bytes, which base64url-encode to the 43-character minimum the RFC allows. */
        fun generate(random: SecureRandom = SecureRandom()): Pkce =
            Pkce(base64Url(ByteArray(VERIFIER_BYTES).also(random::nextBytes)))

        fun fromVerifier(verifier: String): Pkce {
            require(Allowed.matches(verifier)) { "A PKCE verifier is 43-128 unreserved characters" }
            return Pkce(verifier)
        }
    }
}

internal fun base64Url(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

internal fun base64UrlDecode(text: String): ByteArray = Base64.getUrlDecoder().decode(text)

/** A random value for `state` and `nonce`. */
fun randomToken(random: SecureRandom = SecureRandom(), bytes: Int = 16): String =
    base64Url(ByteArray(bytes).also(random::nextBytes))
