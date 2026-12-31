package suwayomi.tachidesk.server.user

import com.auth0.jwt.JWT
import com.auth0.jwt.JWTCreator
import com.auth0.jwt.algorithms.Algorithm
import kotlinx.coroutines.test.runTest
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.time.Instant
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TestTimeSource

class CloudflareAccessTest {
    private val team = "team.cloudflareaccess.com"
    private val keyPair = generateKeyPair()
    private val timeSource = TestTimeSource()
    private var fetches = 0
    private var certs = certsOf("key" to keyPair)

    private val verifier =
        CloudflareAccessVerifier(team, listOf("aud", "other-aud"), timeSource) { url ->
            assertEquals("https://$team/cdn-cgi/access/certs", url)
            fetches++
            certs
        }

    private fun generateKeyPair() = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    private fun certsOf(vararg keys: Pair<String, KeyPair>): String {
        fun encode(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

        return keys.joinToString(prefix = """{"keys":[""", postfix = """],"public_cert":{}}""") { (id, pair) ->
            val key = pair.public as RSAPublicKey
            """{"kid":"$id","kty":"RSA","alg":"RS256","n":"${encode(
                key.modulus.toByteArray(),
            )}","e":"${encode(key.publicExponent.toByteArray())}"}"""
        }
    }

    private fun token(
        pair: KeyPair = keyPair,
        id: String? = "key",
        algorithm: Algorithm = Algorithm.RSA256(pair.public as RSAPublicKey, pair.private as RSAPrivateKey),
        change: JWTCreator.Builder.() -> Unit = {},
    ): String =
        JWT
            .create()
            .withIssuer("https://$team")
            .withAudience("aud")
            .withExpiresAt(Instant.now().plusSeconds(3600))
            .apply { if (id != null) withKeyId(id) }
            .apply(change)
            .sign(algorithm)

    @Test
    fun onlyAcceptsTokensOfTheApplication() =
        runTest {
            assertTrue(verifier.isValid(token()))
            assertTrue(verifier.isValid(token { withAudience("unknown", "other-aud") }))

            assertFalse(verifier.isValid(token { withAudience("unknown") }))
            assertFalse(verifier.isValid(token { withIssuer("https://other.cloudflareaccess.com") }))
            assertFalse(verifier.isValid(token { withExpiresAt(Instant.now().minusSeconds(120)) }))
            assertFalse(verifier.isValid(token { withExpiresAt(null as Instant?) }))
            assertFalse(verifier.isValid(token { withNotBefore(Instant.now().plusSeconds(120)) }))
            assertFalse(verifier.isValid(token(pair = generateKeyPair())))
            assertFalse(verifier.isValid(token(id = null)))
            assertFalse(verifier.isValid(token(algorithm = Algorithm.none())))
            assertFalse(verifier.isValid(token(algorithm = Algorithm.HMAC256(keyPair.public.encoded))))
            assertFalse(verifier.isValid("not a token"))
            assertEquals(1, fetches)
        }

    @Test
    fun loadsChangedKeysWithoutARequestPerToken() =
        runTest {
            assertTrue(verifier.isValid(token()))

            val newKeyPair = generateKeyPair()
            val newToken = token(newKeyPair, "new")
            certs = certsOf("key" to keyPair, "new" to newKeyPair)
            assertFalse(verifier.isValid(newToken))
            assertEquals(1, fetches)
            timeSource += 1.minutes
            assertTrue(verifier.isValid(newToken))
            assertEquals(2, fetches)

            // the known keys stay in use while Cloudflare can't be reached
            certs = "unavailable"
            timeSource += 2.hours
            assertTrue(verifier.isValid(newToken))
            assertTrue(verifier.isValid(token()))
            assertEquals(3, fetches)

            // a removed key is no longer valid
            certs = certsOf("new" to newKeyPair)
            timeSource += 1.minutes
            assertTrue(verifier.isValid(newToken))
            assertFalse(verifier.isValid(token()))
        }

    @Test
    fun acceptsAllFormsOfTheTeam() {
        listOf("team", " team.cloudflareaccess.com ", "https://team.cloudflareaccess.com/").forEach {
            assertEquals(team, CloudflareAccess.normalizeTeamDomain(it))
        }
        assertEquals("", CloudflareAccess.normalizeTeamDomain(" "))
    }
}
