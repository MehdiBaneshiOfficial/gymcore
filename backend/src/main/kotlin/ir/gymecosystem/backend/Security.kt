package ir.gymecosystem.backend

import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.response.*

/** Tenant / auth context attached to an authenticated call. */
data class CallContext(val userId: Long, val roles: Set<String>, val gymId: Long?)

/** Extract and verify bearer token; null when missing/invalid. */
fun ApplicationCall.authContext(): CallContext? {
    val header = request.headers[HttpHeaders.Authorization] ?: return null
    if (!header.startsWith("Bearer ")) return null
    return Auth.verifyAccessToken(header.removePrefix("Bearer ").trim())?.let {
        CallContext(it.userId, it.roles, it.gymId)
    }
}

/** Guard: require JWT auth and (optionally) one of the given roles. */
suspend fun ApplicationCall.requireRole(vararg anyOf: String, block: suspend (CallContext) -> Unit) {
    val ctx = authContext()
    if (ctx == null) { respond(HttpStatusCode.Unauthorized, mapOf("error" to "unauthorized")); return }
    if (anyOf.isNotEmpty() && ctx.roles.intersect(anyOf.toSet()).isEmpty()) {
        respond(HttpStatusCode.Forbidden, mapOf("error" to "forbidden: requires one of ${anyOf.joinToString()}")); return
    }
    block(ctx)
}
