package suwayomi.tachidesk.server.user

/*
 * Copyright (C) Contributors to the Suwayomi project
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.auth0.jwt.exceptions.JWTVerificationException
import dev.icerock.moko.resources.StringResource
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.awaitSuccess
import io.github.oshai.kotlinlogging.KotlinLogging
import io.javalin.http.Context
import io.javalin.http.ForbiddenResponse
import io.javalin.http.HandlerType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import suwayomi.tachidesk.global.impl.sync.SyncHttpClient
import suwayomi.tachidesk.i18n.LocalizationHelper
import suwayomi.tachidesk.i18n.MR
import suwayomi.tachidesk.server.serverConfig
import java.math.BigInteger
import java.security.KeyFactory
import java.security.interfaces.RSAPublicKey
import java.security.spec.RSAPublicKeySpec
import java.util.Base64
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * Login through Cloudflare Access: Cloudflare adds a signed token to every request of a logged-in user. The port of the
 * server can be reachable without Cloudflare, so only requests with a valid token are allowed.
 */
object CloudflareAccess {
    const val TOKEN_HEADER = "Cf-Access-Jwt-Assertion"
    const val TOKEN_COOKIE = "CF_Authorization"

    private var verifier: CloudflareAccessVerifier? = null

    suspend fun requireAccess(ctx: Context) {
        if (isFromOtherSite(ctx)) {
            throw ForbiddenResponse("Requests of other sites are not allowed")
        }

        val verifier = getVerifier() ?: ctx.refuse(MR.strings.cloudflare_access_incomplete)
        val token = ctx.header(TOKEN_HEADER) ?: ctx.cookie(TOKEN_COOKIE)
        if (token.isNullOrBlank()) {
            ctx.refuse(MR.strings.cloudflare_access_required)
        }
        if (!verifier.isValid(token)) {
            ctx.refuse(MR.strings.cloudflare_access_invalid)
        }
    }

    /** The browser also adds the cookie of Cloudflare to requests of other sites. These can only open pages of the UI. */
    private fun isFromOtherSite(ctx: Context): Boolean {
        val site = ctx.header("Sec-Fetch-Site")
        if (site != "cross-site" && site != "same-site") {
            return false
        }

        val isOpeningPage =
            ctx.method() == HandlerType.GET &&
                ctx.header("Sec-Fetch-Mode") == "navigate" &&
                ctx.header("Sec-Fetch-Dest") == "document" &&
                !ctx.path().contains("/api/")
        return !isOpeningPage
    }

    @Synchronized
    private fun getVerifier(): CloudflareAccessVerifier? {
        val teamDomain = normalizeTeamDomain(serverConfig.cloudflareTeamDomain.value)
        val audiences =
            serverConfig.cloudflareAccessAud.value
                .split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
        if (teamDomain.isEmpty() || audiences.isEmpty()) {
            return null
        }

        return verifier?.takeIf { it.teamDomain == teamDomain && it.audiences == audiences }
            ?: CloudflareAccessVerifier(teamDomain, audiences) { url ->
                SyncHttpClient.shared
                    .newCall(GET(url))
                    .awaitSuccess()
                    .use { it.body.string() }
            }.also { verifier = it }
    }

    /** Accepts the name of the team, its domain and its address */
    internal fun normalizeTeamDomain(value: String): String {
        val domain = value.trim().removePrefix("https://").trimEnd('/')
        return if (domain.isEmpty() || domain.contains('.')) domain else "$domain.cloudflareaccess.com"
    }

    private fun Context.refuse(message: StringResource): Nothing =
        throw ForbiddenResponse(message.localized(LocalizationHelper.ctxToLocale(this)))
}

internal class CloudflareAccessVerifier(
    val teamDomain: String,
    val audiences: List<String>,
    private val timeSource: TimeSource = TimeSource.Monotonic,
    private val fetch: suspend (url: String) -> String,
) {
    @Serializable
    private data class Certs(
        val keys: List<Key>,
    )

    @Serializable
    private data class Key(
        val kid: String,
        val kty: String,
        val n: String? = null,
        val e: String? = null,
    )

    private val logger = KotlinLogging.logger {}
    private val json = Json { ignoreUnknownKeys = true }

    private val fetchMutex = Mutex()

    @Volatile
    private var keys = emptyMap<String, RSAPublicKey>()

    @Volatile
    private var fetchedAt: TimeMark? = null
    private var triedAt: TimeMark? = null

    suspend fun isValid(token: String): Boolean =
        try {
            // only the ID of the key is used of the token before its signature is checked
            val key = getKey(JWT.decode(token).keyId)
            if (key == null) {
                logger.warn { "Refused a Cloudflare Access token with an unknown key" }
                false
            } else {
                JWT
                    .require(Algorithm.RSA256(key))
                    .withIssuer("https://$teamDomain")
                    .withAnyOfAudience(*audiences.toTypedArray())
                    .acceptLeeway(LEEWAY.inWholeSeconds)
                    .build()
                    .verify(token)
                    // the library accepts tokens without an expiration
                    .expiresAt != null
            }
        } catch (e: JWTVerificationException) {
            logger.warn { "Refused a Cloudflare Access token: ${e.message}" }
            false
        }

    private suspend fun getKey(id: String?): RSAPublicKey? {
        if (id == null) {
            return null
        }

        val key = keys[id]
        if (key == null || fetchedAt.isOlderThan(KEYS_LIFETIME)) {
            fetchMutex.withLock {
                val isOutdated = keys[id] == null || fetchedAt.isOlderThan(KEYS_LIFETIME)
                // tokens with made up keys must not cause a request each
                if (isOutdated && triedAt.isOlderThan(RETRY_DELAY)) {
                    triedAt = timeSource.markNow()
                    fetchKeys()
                }
            }
        }
        return keys[id]
    }

    private fun TimeMark?.isOlderThan(duration: Duration): Boolean = this == null || elapsedNow() > duration

    private suspend fun fetchKeys() {
        try {
            keys =
                json
                    .decodeFromString<Certs>(fetch("https://$teamDomain/cdn-cgi/access/certs"))
                    .keys
                    .filter { it.kty == "RSA" && it.n != null && it.e != null }
                    .associate { it.kid to createKey(it.n!!, it.e!!) }
            fetchedAt = timeSource.markNow()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // the known keys stay valid
            logger.error(e) { "Failed to get the keys of Cloudflare Access, is the team domain correct?" }
        }
    }

    private fun createKey(
        modulus: String,
        exponent: String,
    ): RSAPublicKey {
        fun decode(value: String) = BigInteger(1, Base64.getUrlDecoder().decode(value))

        return KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(decode(modulus), decode(exponent))) as RSAPublicKey
    }

    private companion object {
        val KEYS_LIFETIME = 1.hours
        val RETRY_DELAY = 30.seconds
        val LEEWAY = 60.seconds
    }
}
