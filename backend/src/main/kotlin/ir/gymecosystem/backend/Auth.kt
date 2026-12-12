package ir.gymecosystem.backend

import io.jsonwebtoken.Jwts
import io.jsonwebtoken.security.Keys
import java.security.MessageDigest
import java.time.Instant
import java.util.*

object Auth {
    private val secret: String get() = System.getenv("GYMEC_JWT_SECRET")
        ?: "dev-only-secret-change-me-dev-only-secret-change-me"

    private val key = Keys.hmacShaKeyFor(secret.toByteArray())

    fun sha256(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    fun randomToken(): String = UUID.randomUUID().toString().replace("-", "")

    /** Access JWT, 12h. Claims: uid, roles (comma-separated), gym (nullable tenant id). */
    fun issueAccessToken(userId: Long, roles: String, gymId: Long?): String {
        val now = Date()
        return Jwts.builder()
            .claim("uid", userId)
            .claim("roles", roles)
            .apply { if (gymId != null) claim("gym", gymId) }
            .issuedAt(now)
            .expiration(Date(now.time + 12 * 3600_000))
            .signWith(key).compact()
    }

    data class Principal(val userId: Long, val roles: Set<String>, val gymId: Long?)

    fun verifyAccessToken(token: String): Principal? = try {
        val c = Jwts.parser().verifyWith(key).build().parseSignedClaims(token).payload
        val roles = (c["roles"] as? String ?: "").split(",").filter { it.isNotBlank() }.toSet()
        Principal(
            userId = (c["uid"] as Number).toLong(),
            roles = roles,
            gymId = (c["gym"] as? Number)?.toLong(),
        )
    } catch (e: Exception) { null }
}
