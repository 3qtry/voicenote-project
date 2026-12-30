package com.example.voicenote.server.service

import at.favre.lib.crypto.bcrypt.BCrypt
import com.auth0.jwt.JWT
import com.auth0.jwt.JWTVerifier
import com.auth0.jwt.algorithms.Algorithm
import com.auth0.jwt.JWTCreator
import com.example.voicenote.server.ServerConfig
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.Base64
import java.util.Date

data class AuthPrincipal(
    val userId: String,
    val sessionId: String,
    val username: String
)

class SecurityService(
    private val config: ServerConfig,
    private val nowMs: () -> Long = { System.currentTimeMillis() }
) {
    private val random = SecureRandom()
    private val jwtAlgorithm = Algorithm.HMAC256(config.jwtSecret)

    fun hashPassword(rawPassword: String): String {
        return BCrypt.withDefaults().hashToString(config.bcryptCost, rawPassword.toCharArray())
    }

    fun verifyPassword(rawPassword: String, passwordHash: String): Boolean {
        return BCrypt.verifyer().verify(rawPassword.toCharArray(), passwordHash).verified
    }

    fun generateRefreshToken(): String {
        val bytes = ByteArray(32)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    fun sha256Hex(raw: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun constantTimeEquals(a: String, b: String): Boolean {
        return MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))
    }

    fun createAccessToken(userId: String, sessionId: String, username: String): Pair<String, Long> {
        val issuedAt = nowMs()
        val expiresAt = issuedAt + config.accessTokenTtlMs
        val builder: JWTCreator.Builder = JWT.create()
            .withIssuer(config.jwtIssuer)
            .withAudience(config.jwtAudience)
            .withSubject(userId)
            .withClaim(CLAIM_SESSION_ID, sessionId)
            .withClaim(CLAIM_USERNAME, username)
            .withIssuedAt(Date(issuedAt))
            .withExpiresAt(Date(expiresAt))
        return builder.sign(jwtAlgorithm) to expiresAt
    }

    fun buildJwtVerifier(): JWTVerifier {
        val dynamicClock = object : Clock() {
            override fun getZone(): ZoneId = ZoneId.of("UTC")
            override fun withZone(zone: ZoneId): Clock = this
            override fun instant(): Instant = Instant.ofEpochMilli(nowMs())
        }
        val verification = JWT.require(jwtAlgorithm)
            .withIssuer(config.jwtIssuer)
            .withAudience(config.jwtAudience) as com.auth0.jwt.JWTVerifier.BaseVerification
        return verification.build(dynamicClock)
    }

    companion object {
        const val CLAIM_SESSION_ID = "sid"
        const val CLAIM_USERNAME = "usr"
    }
}
