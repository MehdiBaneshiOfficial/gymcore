package ir.gymecosystem.backend

import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.testing.*
import io.ktor.server.routing.*
import kotlinx.serialization.json.*
import java.sql.DriverManager
import kotlin.test.*

/**
 * Integration tests over the real HTTP layer with a private in-memory H2 DB.
 * Shared across the class (companion) so seed data persists between tests.
 */
class BackendIntegrationTest {
    companion object {
        private val db: Database = run {
            val url = "jdbc:h2:mem:gymecit;MODE=PostgreSQL;DB_CLOSE_DELAY=-1"
            org.flywaydb.core.Flyway.configure().dataSource(url, "sa", "").load().migrate()
            Database(DriverManager.getConnection(url, "sa", ""))
        }
        private fun db() = db
    }

    private class CapturedSms : SmsProvider {
        var lastCode: String? = null
        var lastPhone: String? = null
        override fun sendOtp(phone: String, code: String) { lastPhone = phone; lastCode = code }
    }

    private fun testApp(block: suspend ApplicationTestBuilder.(CapturedSms) -> Unit) = testApplication {
        val sms = CapturedSms()
        // test client must be able to send/receive JSON
        client.config {
            install(io.ktor.client.plugins.contentnegotiation.ContentNegotiation) {
                register(io.ktor.http.ContentType.Application.Json, io.ktor.serialization.jackson.JacksonConverter())
            }
        }
            application {
                configureSerialization()
                // wire routing with our db + captured sms (same core as prod, only SmsProvider differs)
                val auth = AuthService(db, sms)
                val memberships = MembershipService(db)
                val gyms = GymService(db)
                val dashboards = DashboardService(db)
                this@application.routing { coreRoutes(db, auth, memberships); phase2Routes(gyms); dashboardRoutes(dashboards) }
            }
        block(sms)
    }

    private fun seedGym(ownerPhone: String, name: String, slug: String): Pair<Long, Long> =
        db.withTx { c ->
            c.prepareStatement("INSERT INTO users(phone) VALUES(?)").use { it.setString(1, ownerPhone); it.executeUpdate() }
            val uid = MembershipService.lastId(c)
            c.prepareStatement("INSERT INTO gyms(owner_user_id, name, slug, status) VALUES(?,?,?,'APPROVED')").use {
                it.setLong(1, uid); it.setString(2, name); it.setString(3, slug); it.executeUpdate()
            }
            val gymId = MembershipService.lastId(c)
            c.prepareStatement("INSERT INTO gym_staff(gym_id, user_id, role_id) VALUES(?,?,'GYM_MANAGER')").use {
                it.setLong(1, gymId); it.setLong(2, uid); it.executeUpdate()
            }
            Pair(uid, gymId)
        }

    private fun seedPlan(gymId: Long, price: Long, days: Int, sessions: Int?, hours: String? = null): Long =
        db.withTx { c ->
            c.prepareStatement("""INSERT INTO membership_plans(gym_id, title, price_toman, duration_days, total_sessions, allowed_hours)
                                  VALUES(?,?,?,?,?,?)""").use {
                it.setLong(1, gymId); it.setString(2, "plan-$gymId-${System.nanoTime()}")
                it.setLong(3, price); it.setInt(4, days)
                if (sessions == null) it.setNull(5, java.sql.Types.INTEGER) else it.setInt(5, sessions)
                if (hours == null) it.setNull(6, java.sql.Types.VARCHAR) else it.setString(6, hours)
                it.executeUpdate()
            }
            MembershipService.lastId(c)
        }

    /** Full OTP registration over HTTP; returns access token. */
    private fun registerAndGetToken(phone: String): String {
        var token: String? = null
        testApp { sms ->
            val r1 = client.post("/api/auth/otp/request") {
                contentType(ContentType.Application.Json); setBody("{\"phone\": \"$phone\"}")
            }
            assertEquals(HttpStatusCode.OK, r1.status, r1.bodyAsText())
            val r2 = client.post("/api/auth/otp/verify") {
                contentType(ContentType.Application.Json); setBody("{\"phone\": \"$phone\", \"code\": \"${sms.lastCode}\"}")
            }
            assertEquals(HttpStatusCode.OK, r2.status, r2.bodyAsText())
            token = Json.parseToJsonElement(r2.bodyAsText()).jsonObject["token"]!!.jsonPrimitive.content
        }
        return token!!
    }

    private fun execAs(token: String, path: String, body: Map<String, Any?>): Pair<HttpStatusCode, JsonObject> {
        var st: HttpStatusCode? = null; var obj: JsonObject? = null
        // numbers must stay numbers in the JSON body (routing expects Number for ids/prices)
        val bodyStr = buildString {
            append("{")
            body.entries.forEachIndexed { i, (k, v) ->
                if (i > 0) append(",")
                when (v) {
                    null -> append("\"$k\":null")
                    is Number -> append("\"$k\":$v")
                    is Boolean -> append("\"$k\":$v")
                    else -> append("\"$k\":\"$v\"")
                }
            }
            append("}")
        }
        testApp {
            val r = client.post(path) {
                contentType(ContentType.Application.Json)
                header(HttpHeaders.Authorization, "Bearer $token")
                setBody(bodyStr)
            }
            st = r.status
            obj = Json.parseToJsonElement(r.bodyAsText()).let { it as? JsonObject ?: JsonObject(emptyMap()) }
        }
        return st!! to obj!!
    }

    private fun execCheckIn(token: String, gymId: Long, qr: String): Pair<HttpStatusCode, JsonObject> =
        execAs(token, "/api/gyms/$gymId/checkin", mapOf("qrToken" to qr))

    private fun makeMemberAndStaff(gymId: Long, phone: String, qr: String): String {
        db.withTx { c ->
            c.prepareStatement("INSERT INTO users(phone) VALUES(?)").use { it.setString(1, phone); it.executeUpdate() }
            val uid = MembershipService.lastId(c)
            c.prepareStatement("INSERT INTO members(gym_id, user_id, qr_token) VALUES(?,?,?)").use {
                it.setLong(1, gymId); it.setLong(2, uid); it.setString(3, qr); it.executeUpdate()
            }
            c.prepareStatement("INSERT INTO gym_staff(gym_id, user_id, role_id) VALUES(?,?,'RECEPTIONIST')").use {
                it.setLong(1, gymId); it.setLong(2, uid); it.executeUpdate()
            }
        }
        return registerAndGetToken(phone)
    }

    // ===== Tests =====

    @Test fun health() = testApp { assertEquals(HttpStatusCode.OK, client.get("/health").status) }

    @Test fun otpRejectsBadCode() = testApp {
        client.post("/api/auth/otp/request") {
            contentType(ContentType.Application.Json); setBody("{\"phone\": \"09129990001\"}")
        }
        val resp = client.post("/api/auth/otp/verify") {
            contentType(ContentType.Application.Json); setBody("{\"phone\": \"09129990001\", \"code\": \"000000\"}")
        }
        assertEquals(HttpStatusCode.Unauthorized, resp.status)
    }

    @Test fun otpRejectsInvalidPhone() = testApp {
        val resp = client.post("/api/auth/otp/request") {
            contentType(ContentType.Application.Json); setBody("{\"phone\": \"12345\"}")
        }
        assertEquals(HttpStatusCode.BadRequest, resp.status)
    }

    @Test fun purchaseAddsFivePercentOnTopAndBalancesLedger() {
        val (ownerId, gymId) = seedGym("09129990010", "Power Gym", "power-gym")
        val planId = seedPlan(gymId, price = 2_000_000, days = 30, sessions = 12)
        val token = makeMemberAndStaff(gymId, "09129990011", "qrtok-a")
        val (st, json) = execAs(token, "/api/gyms/$gymId/memberships/purchase",
            mapOf("planId" to planId, "method" to "CASH", "isFirstRegistration" to true, "idempotencyKey" to "it-key-1"))
        assertEquals(HttpStatusCode.OK, st, json.toString())
        assertEquals(100_000L, json["platformFeeToman"]!!.jsonPrimitive.content.toLong())
        assertEquals(2_100_000L, json["totalToman"]!!.jsonPrimitive.content.toLong())
        // idempotency
        val (st2, json2) = execAs(token, "/api/gyms/$gymId/memberships/purchase",
            mapOf("planId" to planId, "method" to "CASH", "idempotencyKey" to "it-key-1"))
        assertEquals(json["paymentId"], json2["paymentId"])
        // ledger balanced
        val paymentId = json["paymentId"]!!.jsonPrimitive.content.toLong()
        val balanced = db.query { c ->
            c.prepareStatement("""SELECT
                SUM(CASE WHEN direction='DEBIT' THEN amount_toman ELSE 0 END),
                SUM(CASE WHEN direction='CREDIT' THEN amount_toman ELSE 0 END)
                FROM ledger_entries WHERE payment_id=?""").use {
                it.setLong(1, paymentId); val rs = it.executeQuery(); rs.next(); rs.getLong(1) == rs.getLong(2)
            }
        }
        assertTrue(balanced, "ledger must balance per payment")
        // platform fee on platform book
        val feeOnPlatformBook = db.query { c ->
            c.prepareStatement("SELECT COUNT(*) FROM ledger_entries WHERE payment_id=? AND account='PLATFORM_FEE_REVENUE' AND gym_id IS NULL").use {
                it.setLong(1, paymentId); val rs = it.executeQuery(); rs.next(); rs.getInt(1)
            }
        }
        assertEquals(1, feeOnPlatformBook)
    }

    @Test fun tenantIsolationMemberCannotBuyInOtherGym() {
        val (_, gymA) = seedGym("09129990020", "Gym A", "gym-a")
        val (_, gymB) = seedGym("09129990021", "Gym B", "gym-b")
        val planA = seedPlan(gymA, 500_000, 30, null)
        val planB = seedPlan(gymB, 300_000, 30, null)
        val token = makeMemberAndStaff(gymA, "09129990022", "qrtok-iso")
        val (stA, _) = execAs(token, "/api/gyms/$gymA/memberships/purchase", mapOf("planId" to planA, "method" to "CASH"))
        assertEquals(HttpStatusCode.OK, stA)
        val (stB, _) = execAs(token, "/api/gyms/$gymB/memberships/purchase", mapOf("planId" to planB, "method" to "CASH"))
        assertEquals(HttpStatusCode.Forbidden, stB)
    }

    @Test fun checkInEnforcesSessionsAndDoubleEntry() {
        val (_, gymId) = seedGym("09129990030", "Gym C", "gym-c")
        val planId = seedPlan(gymId, 100_000, 30, sessions = 2, hours = "00:00-23:59")
        val token = makeMemberAndStaff(gymId, "09129990031", "qr-rules")
        execAs(token, "/api/gyms/$gymId/memberships/purchase", mapOf("planId" to planId, "method" to "CASH"))
        // 1st ok
        assertEquals(HttpStatusCode.OK, execCheckIn(token, gymId, "qr-rules").first)
        // double check-in blocked
        assertEquals(HttpStatusCode.Forbidden, execCheckIn(token, gymId, "qr-rules").first)
        // unknown qr
        assertEquals(HttpStatusCode.Forbidden, execCheckIn(token, gymId, "nope").first)
        // check out then 2nd session ok
        db.withTx { c -> c.prepareStatement("UPDATE attendance SET check_out=CURRENT_TIMESTAMP WHERE check_out IS NULL").use { it.executeUpdate() } }
        assertEquals(HttpStatusCode.OK, execCheckIn(token, gymId, "qr-rules").first)
        // 3rd: sessions exhausted
        db.withTx { c -> c.prepareStatement("UPDATE attendance SET check_out=CURRENT_TIMESTAMP WHERE check_out IS NULL").use { it.executeUpdate() } }
        val (st5, json5) = execCheckIn(token, gymId, "qr-rules")
        assertEquals(HttpStatusCode.Forbidden, st5)
        assertEquals("no sessions left", json5["reason"]!!.jsonPrimitive.content)
    }

    @Test fun unauthenticatedPurchaseRejected() {
        val (_, gymId) = seedGym("09129990040", "Gym D", "gym-d")
        val planId = seedPlan(gymId, 100_000, 30, null)
        var st: HttpStatusCode? = null
        testApp {
            val r = client.post("/api/gyms/$gymId/memberships/purchase") {
                contentType(ContentType.Application.Json)
                setBody("{\"planId\": \"$planId\", \"method\": \"CASH\"}")
            }
            st = r.status
        }
        assertEquals(HttpStatusCode.Unauthorized, st)
    }

    // ===== Phase 2 =====

    /** Make the given user id a PLATFORM_ADMIN via the settings bootstrap. */
    private fun makePlatformAdmin(userId: Long) =
        db.withTx { c ->
            c.prepareStatement(
                "MERGE INTO platform_settings(setting_key, setting_value) KEY(setting_key) VALUES('platform.super_admin_user', ?)").use {
                it.setString(1, userId.toString()); it.executeUpdate()
            }
        }

    private fun getJson(token: String?, path: String): Pair<HttpStatusCode, JsonElement> {
        var st: HttpStatusCode? = null; var el: JsonElement? = null
        testApp {
            val r = client.get(path) { if (token != null) header(HttpHeaders.Authorization, "Bearer $token") }
            st = r.status; el = Json.parseToJsonElement(r.bodyAsText())
        }
        return st!! to el!!
    }

    @Test fun gymRegistrationNeedsAdminApproval() {
        // ordinary user registers a gym
        val ownerToken = registerAndGetToken("09129990050")
        val (stReg, regJson) = execAs(ownerToken, "/api/gyms/register",
            mapOf("name" to "Olympia", "slug" to "olympia-${System.nanoTime()}", "city" to "Tehran"))
        assertEquals(HttpStatusCode.OK, stReg, regJson.toString())
        val newGymId = regJson["gymId"]!!.jsonPrimitive.content.toLong()
        // the new gym is NOT in the public catalog yet
        testApp {
            val r = client.get("/api/gyms")
            assertFalse(r.bodyAsText().contains("olympia-"))
        }
        // a non-admin cannot list the admin queue
        assertEquals(HttpStatusCode.Forbidden, getJson(ownerToken, "/api/admin/gyms").first)
        // seed a platform admin and approve
        val adminId = db.withTx { c ->
            c.prepareStatement("INSERT INTO users(phone) VALUES('09129990051')").use { it.executeUpdate() }
            MembershipService.lastId(c)
        }
        makePlatformAdmin(adminId)
        val adminToken = registerAndGetToken("09129990051")
        val (stList, listEl) = getJson(adminToken, "/api/admin/gyms?status=PENDING")
        assertEquals(HttpStatusCode.OK, stList)
        assertTrue(listJsonText(listEl).contains("\"status\":\"PENDING\""))
        // approve
        val (stDecision, _) = execAs(adminToken, "/api/admin/gyms/$newGymId/decision", mapOf("decision" to "APPROVED"))
        assertEquals(HttpStatusCode.OK, stDecision)
        // now the gym is public
        testApp {
            val r = client.get("/api/gyms")
            assertTrue(r.bodyAsText().contains("Olympia"), "approved gym must appear in public catalog")
        }
        // and the owner now has GYM_MANAGER on next login (fresh token)
        val ownerToken2 = registerAndGetToken("09129990050")
        val (stBranch, _) = execAs(ownerToken2, "/api/gyms/$newGymId/branches", mapOf("name" to "Central"))
        assertEquals(HttpStatusCode.OK, stBranch, "owner should manage branches after approval")
    }

    private fun listJsonText(el: JsonElement): String = el.toString()

    @Test fun branchCrudAndPlanValidation() {
        val (ownerId, gymId) = seedGym("09129990060", "Gym E", "gym-e")
        val ownerToken = registerAndGetToken("09129990060")
        val strangerToken = registerAndGetToken("09129990061")
        // stranger (manager of no gym) cannot create a branch here
        val (stX, _) = execAs(strangerToken, "/api/gyms/$gymId/branches", mapOf("name" to "Hack Branch"))
        assertEquals(HttpStatusCode.Forbidden, stX)
        // owner creates two branches
        val (st1, j1) = execAs(ownerToken, "/api/gyms/$gymId/branches", mapOf("name" to "North", "city" to "Tehran"))
        assertEquals(HttpStatusCode.OK, st1, j1.toString())
        val (st2, _) = execAs(ownerToken, "/api/gyms/$gymId/branches", mapOf("name" to "South"))
        assertEquals(HttpStatusCode.OK, st2)
        // list shows both
        val (stL, listEl) = getJson(ownerToken, "/api/gyms/$gymId/branches")
        assertEquals(HttpStatusCode.OK, stL)
        assertEquals(2, listEl.jsonArray.size)
        // deactivate one
        val branchId = j1["branchId"]!!.jsonPrimitive.content.toLong()
        val stDel = run {
            var s: HttpStatusCode? = null
            testApp {
                val r = client.delete("/api/gyms/$gymId/branches/$branchId") {
                    header(HttpHeaders.Authorization, "Bearer $ownerToken")
                }
                s = r.status
            }
            s!!
        }
        assertEquals(HttpStatusCode.NoContent, stDel)
        // plan validation: bad hours rejected
        val (stBad, _) = execAs(ownerToken, "/api/gyms/$gymId/plans",
            mapOf("title" to "Bad", "priceToman" to 100, "durationDays" to 30, "allowedHours" to "25:00-99:00"))
        assertEquals(HttpStatusCode.BadRequest, stBad)
        // good plan created, then patched
        val (stP, pj) = execAs(ownerToken, "/api/gyms/$gymId/plans",
            mapOf("title" to "Monthly", "priceToman" to 800_000, "durationDays" to 30, "totalSessions" to 20))
        assertEquals(HttpStatusCode.OK, stP, pj.toString())
        val planId = pj["planId"]!!.jsonPrimitive.content.toLong()
        var stPatch: HttpStatusCode? = null
        testApp {
            val r = client.patch("/api/gyms/$gymId/plans/$planId") {
                contentType(ContentType.Application.Json)
                header(HttpHeaders.Authorization, "Bearer $ownerToken")
                setBody("{\"priceToman\": 900000, \"isActive\": false}")
            }
            stPatch = r.status
        }
        assertEquals(HttpStatusCode.OK, stPatch)
        // deactivated plan disappears from the public plan list
        testApp {
            val r = client.get("/api/gyms/$gymId/plans")
            assertFalse(r.bodyAsText().contains("Monthly"))
        }
        // audit trail recorded the plan creation
        val audits = db.query { c ->
            c.prepareStatement("SELECT COUNT(*) FROM audit_logs WHERE gym_id=? AND action='PLAN_CREATED'").use {
                it.setLong(1, gymId); val rs = it.executeQuery(); rs.next(); rs.getInt(1)
            }
        }
        assertEquals(1, audits)
        Unit
    }

    @Test fun memberSelfServiceAndQrRotation() {
        val (_, gymId) = seedGym("09129990070", "Gym F", "gym-f")
        val planId = seedPlan(gymId, 400_000, 30, sessions = 10)
        val memberToken = makeMemberAndStaff(gymId, "09129990071", "qr-old-token")
        execAs(memberToken, "/api/gyms/$gymId/memberships/purchase", mapOf("planId" to planId, "method" to "CASH"))
        // self-view: memberships list has one active row with correct math
        val (stM, mEl) = getJson(memberToken, "/api/me/memberships")
        assertEquals(HttpStatusCode.OK, stM)
        val arr = mEl.jsonArray
        assertEquals(1, arr.size)
        val first = arr[0].jsonObject
        assertTrue(first["planTitle"]!!.jsonPrimitive.content.startsWith("plan-"))
        assertEquals(10, first["sessionsTotal"]!!.jsonPrimitive.int)
        assertEquals(0, first["sessionsUsed"]!!.jsonPrimitive.int)
        assertEquals(30, first["daysLeft"]!!.jsonPrimitive.int)
        val staff = makeMemberAndStaff(gymId, "09129990072", "unused")
        // rotate QR
        val (stRot, rotEl) = execAs(memberToken, "/api/me/qr/rotate", mapOf())
        assertEquals(HttpStatusCode.OK, stRot, rotEl.toString())
        val newQr = rotEl["qrToken"]!!.jsonPrimitive.content
        assertNotEquals("qr-old-token", newQr)
        // old token no longer authenticates check-in; new one does
        val (stOld, oldJson) = execCheckIn(staff, gymId, "qr-old-token")
        assertEquals(HttpStatusCode.Forbidden, stOld)
        assertEquals("member not found in this gym", oldJson["reason"]!!.jsonPrimitive.content)
        val (stNew, _) = execCheckIn(staff, gymId, newQr)
        assertEquals(HttpStatusCode.OK, stNew)
    }

    @Test fun managerDashboardAggregatesAndTenantIsolation() {
        val (_, gymId) = seedGym("09129990080", "Gym G", "gym-g")
        val (_, otherGymId) = seedGym("09129990081", "Gym H", "gym-h")
        val managerToken = registerAndGetToken("09129990080")
        val planId = seedPlan(gymId, 300_000, 30, sessions = 8)
        val memberToken = makeMemberAndStaff(gymId, "09129990082", "qr-dash")
        // two purchases (10% total fee each on top: 5% default)
        execAs(memberToken, "/api/gyms/$gymId/memberships/purchase", mapOf("planId" to planId, "method" to "CASH"))
        execAs(memberToken, "/api/gyms/$gymId/memberships/purchase",
            mapOf("planId" to planId, "method" to "CASH", "idempotencyKey" to "dash-2"))
        // a check-in today
        val staffToken = makeMemberAndStaff(gymId, "09129990083", "unused-qr")
        execCheckIn(staffToken, gymId, "qr-dash")

        val (st, json) = getJson(managerToken, "/api/gyms/$gymId/dashboard")
        assertEquals(HttpStatusCode.OK, st)
        val obj = json.jsonObject
        // makeMemberAndStaff also creates a member record for the staff user -> 2 member rows
        assertEquals(2, obj["totalMembers"]!!.jsonPrimitive.int)
        assertEquals(2, obj["activeMemberships"]!!.jsonPrimitive.int)
        assertEquals(1, obj["todayCheckins"]!!.jsonPrimitive.int)
        assertEquals(1, obj["membersCurrentlyInside"]!!.jsonPrimitive.int)
        // lifetime revenue = 2 * 315,000 (300k tuition + 15k fee)
        assertEquals(600_000L, obj["lifetimeTuitionToman"]!!.jsonPrimitive.long)
        assertEquals(30_000L, obj["lifetimePlatformFeeToman"]!!.jsonPrimitive.long)
        assertEquals(630_000L, obj["lifetimeTotalToman"]!!.jsonPrimitive.long)

        // revenue series: one bucket (today), matching totals
        val (stR, rEl) = getJson(managerToken, "/api/gyms/$gymId/dashboard/revenue?days=7")
        assertEquals(HttpStatusCode.OK, stR)
        assertEquals(1, rEl.jsonArray.size)
        assertEquals(630_000L, rEl.jsonArray[0].jsonObject["totalToman"]!!.jsonPrimitive.long)

        // top plans: plan-<gymId> sold 2
        val (stT, tEl) = getJson(managerToken, "/api/gyms/$gymId/dashboard/top-plans")
        assertEquals(HttpStatusCode.OK, stT)
        assertEquals(2, tEl.jsonArray[0].jsonObject["sold"]!!.jsonPrimitive.int)

        // tenant isolation: manager of gym G cannot read gym H dashboard
        assertEquals(HttpStatusCode.Forbidden, getJson(managerToken, "/api/gyms/$otherGymId/dashboard").first)
        // and a plain member cannot read any dashboard
        assertEquals(HttpStatusCode.Forbidden, getJson(memberToken, "/api/gyms/$gymId/dashboard").first)
    }
}
