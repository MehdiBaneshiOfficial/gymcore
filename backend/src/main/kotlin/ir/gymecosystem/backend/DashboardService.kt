package ir.gymecosystem.backend

import java.sql.Connection

/**
 * Phase 2b: read-only aggregates for the gym manager dashboard.
 * All numbers come from server-side SQL scoped to ONE gym_id (tenant isolation);
 * money figures are plain long Tomans summed from the payments/ledger tables.
 */
class DashboardService(private val db: Database) {

    /** Snapshot of the gym right now: members, active memberships, attendance, revenue. */
    fun overview(gymId: Long): Map<String, Any?> = db.query { c ->
        val members = count(c, "SELECT COUNT(*) FROM members WHERE gym_id=?", gymId)
        val activeMemberships = count(c, "SELECT COUNT(*) FROM memberships WHERE gym_id=? AND status='ACTIVE'", gymId)
        val expiredMemberships = count(c, "SELECT COUNT(*) FROM memberships WHERE gym_id=? AND ends_at < CURRENT_DATE", gymId)
        val todayCheckins = count(c,
            "SELECT COUNT(*) FROM attendance WHERE gym_id=? AND CAST(check_in AS DATE)=CURRENT_DATE", gymId)
        val openVisits = count(c,
            "SELECT COUNT(*) FROM attendance WHERE gym_id=? AND check_out IS NULL", gymId)

        // revenue lifetime (PAID only) from the payments table — single source of truth
        val rev = c.prepareStatement(
            """SELECT COALESCE(SUM(tuition_toman),0), COALESCE(SUM(platform_fee_toman),0), COALESCE(SUM(total_toman),0)
               FROM payments WHERE gym_id=? AND status='PAID'""").use { ps ->
            ps.setLong(1, gymId)
            ps.executeQuery().let { rs -> rs.next(); Triple(rs.getLong(1), rs.getLong(2), rs.getLong(3)) }
        }
        mapOf(
            "gymId" to gymId,
            "totalMembers" to members,
            "activeMemberships" to activeMemberships,
            "expiredMemberships" to expiredMemberships,
            "todayCheckins" to todayCheckins,
            "membersCurrentlyInside" to openVisits,
            "lifetimeTuitionToman" to rev.first,
            "lifetimePlatformFeeToman" to rev.second,
            "lifetimeTotalToman" to rev.third)
    }

    /** Daily revenue for the last N days (inclusive of today), oldest first — chart-ready. */
    fun revenueSeries(gymId: Long, days: Int): List<Map<String, Any?>> = db.query { c ->
        val n = days.coerceIn(1, 90)
        val since = java.sql.Date.valueOf(java.time.LocalDate.now().minusDays((n - 1).toLong()))
        c.prepareStatement(
            """SELECT CAST(paid_at AS DATE) AS d, SUM(total_toman) AS total, SUM(platform_fee_toman) AS fee
               FROM payments
               WHERE gym_id=? AND status='PAID' AND paid_at >= ?
               GROUP BY CAST(paid_at AS DATE) ORDER BY d""").use { ps ->
            ps.setLong(1, gymId); ps.setDate(2, since)
            ps.executeQuery().let { rs ->
                val out = mutableListOf<Map<String, Any?>>()
                while (rs.next()) out.add(mapOf(
                    "date" to rs.getString("d"),
                    "totalToman" to rs.getLong("total"),
                    "platformFeeToman" to rs.getLong("fee")))
                out
            }
        }
    }

    /** Top-selling plans by purchase count, capped at limit. */
    fun topPlans(gymId: Long, limit: Int = 5): List<Map<String, Any?>> = db.query { c ->
        c.prepareStatement(
            """SELECT mp.title, COUNT(ms.id) AS sold, COALESCE(SUM(mp.price_toman),0) AS gross
               FROM memberships ms JOIN membership_plans mp ON mp.id = ms.plan_id
               WHERE ms.gym_id=? GROUP BY mp.id, mp.title ORDER BY sold DESC, mp.id LIMIT ?""").use { ps ->
            ps.setLong(1, gymId); ps.setInt(2, limit.coerceIn(1, 20))
            ps.executeQuery().let { rs ->
                val out = mutableListOf<Map<String, Any?>>()
                while (rs.next()) out.add(mapOf(
                    "planTitle" to rs.getString("title"),
                    "sold" to rs.getInt("sold"),
                    "grossToman" to rs.getLong("gross")))
                out
            }
        }
    }

    private fun count(c: Connection, sql: String, gymId: Long): Long =
        c.prepareStatement(sql).use { ps ->
            ps.setLong(1, gymId); val rs = ps.executeQuery(); rs.next(); rs.getLong(1)
        }
}
