package ir.gymecosystem.client

import io.ktor.client.*
import io.ktor.client.call.*
import io.ktor.client.engine.*
import io.ktor.client.engine.apache.*
import io.ktor.client.plugins.contentnegotiation.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import kotlinx.serialization.json.Json

/**
 * Typed client for the GYM ECOSYSTEM REST API.
 * Shared by the desktop and Android apps: they only differ in UI,
 * never in protocol logic. All DTOs are @Serializable; money is Long Tomans.
 * HTTP engine is injectable (default Apache = blocking I/O; works in
 * restricted sandboxes where CIO's NIO connect is refused).
 */
class GymApiClient(
    baseUrl: String = "http://127.0.0.1:8080",
    engine: HttpClientEngine = Apache.create(),
    tokenProvider: () -> String? = { null },
) {
    val http = HttpClient(engine) {
        expectSuccess = false
        install(ContentNegotiation) {
            json(Json { ignoreUnknownKeys = true; encodeDefaults = true })
        }
    }
    private val base: Url = Url(baseUrl)
    private var tokenSlot: () -> String? = tokenProvider

    /** Set/replace the bearer token after login without recreating the client. */
    fun setToken(token: String?) { tokenSlot = { token } }

    private fun path(p: String): String = base.toString().trimEnd('/') + p

    private suspend fun get(p: String): HttpResponse =
        http.get(path(p)) { tokenSlot()?.let { header(HttpHeaders.Authorization, "Bearer $it") } }

    private suspend fun post(p: String, body: Any): HttpResponse =
        http.post(path(p)) {
            contentType(ContentType.Application.Json)
            tokenSlot()?.let { header(HttpHeaders.Authorization, "Bearer $it") }
            setBody(body)
        }

    // ---------- Auth ----------

    /** Returns true when the OTP was accepted (server logs the code in dev). */
    suspend fun requestOtp(phone: String): Boolean =
        post("/api/auth/otp/request", mapOf("phone" to phone)).status == HttpStatusCode.OK

    /** Returns token + isNewUser on success; null on wrong/expired code. */
    suspend fun verifyOtp(phone: String, code: String): VerifyOtpResponse? {
        val res = post("/api/auth/otp/verify", mapOf("phone" to phone, "code" to code))
        return if (res.status == HttpStatusCode.OK) res.body() else null
    }

    @kotlinx.serialization.Serializable
    data class VerifyOtpResponse(val token: String, val isNewUser: Boolean, val roles: List<String> = emptyList())

    // ---------- Public catalog ----------

    suspend fun gyms(): List<GymSummary> = get("/api/gyms").body()

    @kotlinx.serialization.Serializable
    data class GymSummary(
        val id: Long, val name: String, val slug: String,
        val city: String? = null, val address: String? = null, val phone: String? = null)

    suspend fun plans(gymId: Long): List<PlanSummary> = get("/api/gyms/$gymId/plans").body()

    @kotlinx.serialization.Serializable
    data class PlanSummary(
        val id: Long, val title: String, val priceToman: Long, val durationDays: Int,
        val totalSessions: Int? = null, val allowedHours: String? = null, val multiBranch: Boolean = false)

    // ---------- Manager dashboard ----------

    suspend fun dashboard(gymId: Long): DashboardOverview = get("/api/gyms/$gymId/dashboard").body()

    @kotlinx.serialization.Serializable
    data class DashboardOverview(
        val gymId: Long, val totalMembers: Long, val activeMemberships: Long, val expiredMemberships: Long,
        val todayCheckins: Long, val membersCurrentlyInside: Long,
        val lifetimeTuitionToman: Long, val lifetimePlatformFeeToman: Long, val lifetimeTotalToman: Long)

    // ---------- Member self-service ----------

    suspend fun myMemberships(): List<MembershipStatus> = get("/api/me/memberships").body()

    @kotlinx.serialization.Serializable
    data class MembershipStatus(
        val id: Long, val planTitle: String, val startsAt: String, val endsAt: String,
        val daysLeft: Long, val sessionsTotal: Int? = null, val sessionsUsed: Int,
        val sessionsLeft: Int? = null, val allowedHours: String? = null, val status: String)

    suspend fun rotateQr(): RotateQrResponse = post("/api/me/qr/rotate", emptyMap<String, String>()).body()

    @kotlinx.serialization.Serializable
    data class RotateQrResponse(val qrToken: String)
}
