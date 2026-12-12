package ir.gymecosystem.backend

import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

fun Application.configureRouting(db: Database) {
    val auth = AuthService(db, ConsoleSmsProvider())
    val memberships = MembershipService(db)
    val gyms = GymService(db)
    val dashboards = DashboardService(db)
    routing { coreRoutes(db, auth, memberships); phase2Routes(gyms); dashboardRoutes(dashboards) }
}

fun Routing.coreRoutes(db: Database, auth: AuthService, memberships: MembershipService) {
    get("/health") { call.respond(mapOf("status" to "ok")) }

    // ============ Auth ============
    post("/api/auth/otp/request") {
        val body = call.receive<Map<String, String>>()
        val phone = withContext(Dispatchers.IO) { auth.requestOtp(body["phone"] ?: "") }
        if (phone == null) call.respond(HttpStatusCode.BadRequest, mapOf("error" to "invalid phone"))
        else call.respond(mapOf("phone" to phone, "expiresInSec" to 120))
    }
    post("/api/auth/otp/verify") {
        val body = call.receive<Map<String, String>>()
        val res = withContext(Dispatchers.IO) { auth.verifyOtp(body["phone"] ?: "", body["code"] ?: "") }
        if (res == null) { call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "wrong or expired code")); return@post }
        val (roles, gymId) = withContext(Dispatchers.IO) { auth.rolesFor(res.first) }
        val token = Auth.issueAccessToken(res.first, roles, gymId)
        call.respond(mapOf("token" to token, "isNewUser" to res.second, "roles" to roles.split(",")))
    }

    // ============ Gym catalog (public discovery) ============
    get("/api/gyms") {
        val gyms = withContext(Dispatchers.IO) {
            db.query { c ->
                c.prepareStatement("""SELECT id, name, slug, city, address, phone FROM gyms
                                      WHERE status='APPROVED' ORDER BY id DESC""").use { ps ->
                    ps.executeQuery().let { rs ->
                        val out = mutableListOf<Map<String, Any?>>()
                        while (rs.next()) out.add(mapOf("id" to rs.getLong("id"), "name" to rs.getString("name"),
                            "slug" to rs.getString("slug"), "city" to rs.getString("city"),
                            "address" to rs.getString("address"), "phone" to rs.getString("phone")))
                        out
                    }
                }
            }
        }
        call.respond(gyms)
    }

    // ============ Membership plans (tenant-scoped) ============
    get("/api/gyms/{gymId}/plans") {
        val gymId = call.parameters["gymId"]!!.toLong()
        val plans = withContext(Dispatchers.IO) {
            db.query { c ->
                c.prepareStatement("""SELECT id, title, price_toman, duration_days, total_sessions, allowed_hours, multi_branch
                                      FROM membership_plans WHERE gym_id=? AND is_active=TRUE""").use { ps ->
                    ps.setLong(1, gymId)
                    ps.executeQuery().let { rs ->
                        val out = mutableListOf<Map<String, Any?>>()
                        while (rs.next()) out.add(mapOf(
                            "id" to rs.getLong("id"), "title" to rs.getString("title"),
                            "priceToman" to rs.getLong("price_toman"), "durationDays" to rs.getInt("duration_days"),
                            "totalSessions" to rs.getObject("total_sessions"),
                            "allowedHours" to rs.getString("allowed_hours"),
                            "multiBranch" to rs.getBoolean("multi_branch")))
                        out
                    }
                }
            }
        }
        call.respond(plans)
    }

    // ============ Purchase membership (member self-service) ============
    post("/api/gyms/{gymId}/memberships/purchase") {
        val gymId = call.parameters["gymId"]!!.toLong()
        val body = call.receive<Map<String, Any?>>()
        call.requireRole("MEMBER") { ctx ->
            // tenant safety: member's home gym must match the path gym
            if (ctx.gymId != gymId) { call.respond(HttpStatusCode.Forbidden, mapOf("error" to "not a member of this gym")); return@requireRole }
            val result = withContext(Dispatchers.IO) {
                memberships.purchase(
                    userId = ctx.userId, gymId = gymId,
                    planId = body["planId"].let { (it as? Number)?.toLong() ?: (it as String).toLong() },
                    method = body["method"] as? String ?: "CASH",
                    idempotencyKey = body["idempotencyKey"] as? String,
                    isFirst = body["isFirstRegistration"] as? Boolean ?: false,
                )
            }
            call.respond(mapOf(
                "paymentId" to result.paymentId, "membershipId" to result.membershipId,
                "tuitionToman" to result.tuition, "platformFeeToman" to result.fee,
                "totalToman" to result.total))
        }
    }

    // ============ QR check-in (reception / gate) ============
    post("/api/gyms/{gymId}/checkin") {
        val gymId = call.parameters["gymId"]!!.toLong()
        val body = call.receive<Map<String, String>>()
        call.requireRole("RECEPTIONIST", "GYM_MANAGER") { ctx ->
            if (ctx.gymId != gymId) { call.respond(HttpStatusCode.Forbidden, mapOf("error" to "wrong gym scope")); return@requireRole }
            val result = withContext(Dispatchers.IO) { memberships.checkIn(gymId, body["qrToken"] ?: "") }
            call.respond(if (result.allowed) HttpStatusCode.OK else HttpStatusCode.Forbidden, mapOf(
                "allowed" to result.allowed, "reason" to result.reason,
                "membershipId" to result.membershipId, "daysLeft" to result.daysLeft,
                "sessionsLeft" to result.sessionsLeft))
        }
    }
}

// ============ Phase 2: gym onboarding, branches, plans, member self-service ============
fun Routing.phase2Routes(gyms: GymService) {

    // Any authenticated user registers a gym (starts PENDING)
    post("/api/gyms/register") {
        val b = call.receive<Map<String, Any?>>()
        call.requireRole { ctx ->
            try {
                val gymId = withContext(Dispatchers.IO) {
                    gyms.registerGym(
                        userId = ctx.userId,
                        name = b["name"] as? String ?: "",
                        slug = b["slug"] as? String ?: "",
                        city = b["city"] as? String, address = b["address"] as? String,
                        phone = b["phone"] as? String)
                }
                call.respond(mapOf("gymId" to gymId, "status" to "PENDING"))
            } catch (e: ApiException) { call.respond(HttpStatusCode.fromValue(e.status), mapOf("error" to e.message)) }
        }
    }

    // Platform admin: list all gyms, optionally filtered by status
    get("/api/admin/gyms") {
        call.requireRole("PLATFORM_ADMIN") {
            val status = call.request.queryParameters["status"]
            val list = withContext(Dispatchers.IO) { gyms.listByStatus(status) }
            call.respond(list)
        }
    }

    // Platform admin: approve / reject / suspend
    post("/api/admin/gyms/{gymId}/decision") {
        val gymId = call.parameters["gymId"]!!.toLong()
        val b = call.receive<Map<String, String>>()
        call.requireRole("PLATFORM_ADMIN") { ctx ->
            try {
                withContext(Dispatchers.IO) { gyms.decideGym(gymId, b["decision"] ?: "", ctx.userId) }
                call.respond(mapOf("gymId" to gymId, "decision" to b["decision"]))
            } catch (e: ApiException) { call.respond(HttpStatusCode.fromValue(e.status), mapOf("error" to e.message)) }
        }
    }

    // ----- Branches (manager of the gym) -----
    post("/api/gyms/{gymId}/branches") {
        val gymId = call.parameters["gymId"]!!.toLong()
        val b = call.receive<Map<String, Any?>>()
        call.requireRole("GYM_MANAGER") { ctx ->
            if (ctx.gymId != gymId) { call.respond(HttpStatusCode.Forbidden, mapOf("error" to "wrong gym scope")); return@requireRole }
            try {
                val id = withContext(Dispatchers.IO) {
                    gyms.createBranch(gymId, b["name"] as? String ?: "", b["city"] as? String, b["address"] as? String)
                }
                call.respond(mapOf("branchId" to id))
            } catch (e: ApiException) { call.respond(HttpStatusCode.fromValue(e.status), mapOf("error" to e.message)) }
        }
    }
    get("/api/gyms/{gymId}/branches") {
        val gymId = call.parameters["gymId"]!!.toLong()
        call.requireRole("GYM_MANAGER", "RECEPTIONIST") { ctx ->
            if (ctx.gymId != gymId) { call.respond(HttpStatusCode.Forbidden, mapOf("error" to "wrong gym scope")); return@requireRole }
            call.respond(withContext(Dispatchers.IO) { gyms.listBranches(gymId) })
        }
    }
    delete("/api/gyms/{gymId}/branches/{branchId}") {
        val gymId = call.parameters["gymId"]!!.toLong()
        val branchId = call.parameters["branchId"]!!.toLong()
        call.requireRole("GYM_MANAGER") { ctx ->
            if (ctx.gymId != gymId) { call.respond(HttpStatusCode.Forbidden, mapOf("error" to "wrong gym scope")); return@requireRole }
            try {
                withContext(Dispatchers.IO) { gyms.deactivateBranch(gymId, branchId) }
                call.respond(HttpStatusCode.NoContent)
            } catch (e: ApiException) { call.respond(HttpStatusCode.fromValue(e.status), mapOf("error" to e.message)) }
        }
    }

    // ----- Plans (manager of the gym) -----
    post("/api/gyms/{gymId}/plans") {
        val gymId = call.parameters["gymId"]!!.toLong()
        val b = call.receive<Map<String, Any?>>()
        call.requireRole("GYM_MANAGER") { ctx ->
            if (ctx.gymId != gymId) { call.respond(HttpStatusCode.Forbidden, mapOf("error" to "wrong gym scope")); return@requireRole }
            try {
                val id = withContext(Dispatchers.IO) {
                    gyms.createPlan(
                        gymId = gymId,
                        title = b["title"] as? String ?: "",
                        priceToman = (b["priceToman"] as? Number)?.toLong() ?: -1,
                        durationDays = (b["durationDays"] as? Number)?.toInt() ?: -1,
                        totalSessions = (b["totalSessions"] as? Number)?.toInt(),
                        allowedHours = b["allowedHours"] as? String,
                        multiBranch = b["multiBranch"] as? Boolean ?: false,
                        description = b["description"] as? String)
                }
                call.respond(mapOf("planId" to id))
            } catch (e: ApiException) { call.respond(HttpStatusCode.fromValue(e.status), mapOf("error" to e.message)) }
        }
    }
    patch("/api/gyms/{gymId}/plans/{planId}") {
        val gymId = call.parameters["gymId"]!!.toLong()
        val planId = call.parameters["planId"]!!.toLong()
        val b = call.receive<Map<String, Any?>>()
        call.requireRole("GYM_MANAGER") { ctx ->
            if (ctx.gymId != gymId) { call.respond(HttpStatusCode.Forbidden, mapOf("error" to "wrong gym scope")); return@requireRole }
            try {
                val plan = withContext(Dispatchers.IO) {
                    gyms.updatePlan(
                        gymId = gymId, planId = planId,
                        title = b["title"] as? String,
                        priceToman = (b["priceToman"] as? Number)?.toLong(),
                        durationDays = (b["durationDays"] as? Number)?.toInt(),
                        totalSessions = (b["totalSessions"] as? Number)?.toInt(),
                        allowedHours = b["allowedHours"] as? String,
                        isActive = b["isActive"] as? Boolean)
                }
                call.respond(plan)
            } catch (e: ApiException) { call.respond(HttpStatusCode.fromValue(e.status), mapOf("error" to e.message)) }
        }
    }

    // ----- Member self-service -----
    get("/api/me/memberships") {
        call.requireRole("MEMBER") { ctx ->
            val gymId = ctx.gymId ?: run { call.respond(HttpStatusCode.Forbidden, mapOf("error" to "no home gym")); return@requireRole }
            call.respond(withContext(Dispatchers.IO) { gyms.myMemberships(ctx.userId, gymId) })
        }
    }
    post("/api/me/qr/rotate") {
        call.requireRole("MEMBER") { ctx ->
            val gymId = ctx.gymId ?: run { call.respond(HttpStatusCode.Forbidden, mapOf("error" to "no home gym")); return@requireRole }
            try {
                val token = withContext(Dispatchers.IO) { gyms.rotateQr(ctx.userId, gymId) }
                call.respond(mapOf("qrToken" to token))
            } catch (e: ApiException) { call.respond(HttpStatusCode.fromValue(e.status), mapOf("error" to e.message)) }
        }
    }
}

// ============ Phase 2b: manager dashboard (read-only aggregates) ============
fun Routing.dashboardRoutes(dashboards: DashboardService) {

    get("/api/gyms/{gymId}/dashboard") {
        val gymId = call.parameters["gymId"]!!.toLong()
        call.requireRole("GYM_MANAGER") { ctx ->
            if (ctx.gymId != gymId) { call.respond(HttpStatusCode.Forbidden, mapOf("error" to "wrong gym scope")); return@requireRole }
            call.respond(withContext(Dispatchers.IO) { dashboards.overview(gymId) })
        }
    }

    get("/api/gyms/{gymId}/dashboard/revenue") {
        val gymId = call.parameters["gymId"]!!.toLong()
        call.requireRole("GYM_MANAGER") { ctx ->
            if (ctx.gymId != gymId) { call.respond(HttpStatusCode.Forbidden, mapOf("error" to "wrong gym scope")); return@requireRole }
            val days = call.request.queryParameters["days"]?.toInt() ?: 30
            call.respond(withContext(Dispatchers.IO) { dashboards.revenueSeries(gymId, days) })
        }
    }

    get("/api/gyms/{gymId}/dashboard/top-plans") {
        val gymId = call.parameters["gymId"]!!.toLong()
        call.requireRole("GYM_MANAGER") { ctx ->
            if (ctx.gymId != gymId) { call.respond(HttpStatusCode.Forbidden, mapOf("error" to "wrong gym scope")); return@requireRole }
            call.respond(withContext(Dispatchers.IO) { dashboards.topPlans(gymId, 5) })
        }
    }
}
