package ir.gymecosystem.client

import io.ktor.client.engine.*
import io.ktor.server.application.*
import io.ktor.server.routing.*
import io.ktor.server.testing.*
import ir.gymecosystem.backend.*
import java.sql.DriverManager
import kotlinx.coroutines.runBlocking
import kotlin.test.*

/**
 * Client contract test via Ktor's in-process test host (no real sockets —
 * the sandbox JVM refuses loopback HTTP connects while allowing plain TCP).
 * Drives the REAL routing stack through GymApiClient, the same code path
 * the desktop/Android apps use.
 */
class GymApiClientTest {

    companion object {
        private val db: Database = run {
            val url = "jdbc:h2:mem:gymecc;MODE=PostgreSQL;DB_CLOSE_DELAY=-1"
            org.flywaydb.core.Flyway.configure().dataSource(url, "sa", "").load().migrate()
            Database(DriverManager.getConnection(url, "sa", ""))
        }
        private var devCode: String? = null

        private fun Application.testApp() {
            configureSerialization()
            val auth = AuthService(db, object : SmsProvider {
                override fun sendOtp(phone: String, code: String) { devCode = code }
            })
            val memberships = MembershipService(db)
            val gyms = GymService(db)
            val dashboards = DashboardService(db)
            routing { coreRoutes(db, auth, memberships); phase2Routes(gyms); dashboardRoutes(dashboards) }
        }
    }

    @Test fun loginAndDashboardFlow() {
        // seed gym + plan + owner directly in DB
        val gymId = db.withTx { c ->
            c.prepareStatement("INSERT INTO users(phone) VALUES('09129999001')").use { it.executeUpdate() }
            val owner = MembershipService.lastId(c)
            c.prepareStatement("INSERT INTO gyms(owner_user_id, name, slug, status) VALUES(?,?,?,'APPROVED')").use {
                it.setLong(1, owner); it.setString(2, "API Gym"); it.setString(3, "api-gym"); it.executeUpdate()
            }
            val g = MembershipService.lastId(c)
            c.prepareStatement("INSERT INTO gym_staff(gym_id, user_id, role_id) VALUES(?,?,'GYM_MANAGER')").use {
                it.setLong(1, g); it.setLong(2, owner); it.executeUpdate()
            }
            c.prepareStatement("""INSERT INTO membership_plans(gym_id, title, price_toman, duration_days)
                                   VALUES(?, 'API Plan', 250000, 30)""").use { it.setLong(1, g); it.executeUpdate() }
            g
        }

        testApplication {
            application { testApp() }
            runBlocking {
                // GymApiClient over the test-host engine — full serialization round-trip.
                // Test host resolves relative URLs to the in-process app; baseUrl must be
                // localhost:80 (or empty) so DelegatingTestClientEngine accepts the request.
                fun api(token: () -> String? = { null }): GymApiClient =
                    GymApiClient(baseUrl = "http://localhost:80", engine = client.engine, tokenProvider = token)
                val anon = api()
                assertTrue(anon.requestOtp("09129999001"))
                val code = devCode ?: fail("OTP code was not delivered to provider")
                val login = anon.verifyOtp("09129999001", code)
                assertNotNull(login)
                assertTrue("GYM_MANAGER" in login.roles, "roles=${login.roles}")
                // authenticated calls with the token
                val authed = api { login.token }
                val dash = authed.dashboard(gymId)
                assertEquals(0, dash.totalMembers)
                assertEquals(0, dash.lifetimeTotalToman)
                val plans = anon.plans(gymId)
                assertEquals(1, plans.size)
                assertEquals(250_000L, plans[0].priceToman)
                val gyms = anon.gyms()
                assertTrue(gyms.any { it.slug == "api-gym" })
            }
        }
    }
}
