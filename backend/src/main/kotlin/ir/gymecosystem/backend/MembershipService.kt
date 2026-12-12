package ir.gymecosystem.backend

import ir.gymecosystem.shared.Money
import ir.gymecosystem.shared.PlatformFeePolicy
import java.sql.Connection
import java.sql.Date as SqlDate
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime

/**
 * Membership purchase + check-in: all financial math happens HERE (server side).
 * Audit invariant: for every payment we append balanced ledger lines
 *   DEBIT  CASH/GATEWAY  total
 *   CREDIT GYM_REVENUE   tuition
 *   CREDIT PLATFORM_FEE_REVENUE  fee
 */
class MembershipService(private val db: Database) {

    data class PurchaseResult(val paymentId: Long, val membershipId: Long,
                              val tuition: Long, val fee: Long, val total: Long)

    /**
     * Purchase a membership plan. Idempotent via client-supplied idempotency key.
     * Fee policy resolved from platform default + gym override + gym disabled flag.
     */
    fun purchase(userId: Long, gymId: Long, planId: Long, method: String,
                 idempotencyKey: String?, isFirst: Boolean): PurchaseResult = db.withTx { c ->
        // idempotency guard
        if (idempotencyKey != null) {
            c.prepareStatement("SELECT id, tuition_toman, platform_fee_toman, total_toman FROM payments WHERE idempotency_key=?").use { ps ->
                ps.setString(1, idempotencyKey); val rs = ps.executeQuery()
                if (rs.next()) return@withTx PurchaseResult(rs.getLong("id"), -1,
                    rs.getLong("tuition_toman"), rs.getLong("platform_fee_toman"), rs.getLong("total_toman"))
            }
        }
        // plan must belong to tenant
        val plan = c.prepareStatement(
            "SELECT price_toman, duration_days, total_sessions, allowed_hours, multi_branch, is_active FROM membership_plans WHERE id=? AND gym_id=?").use { ps ->
            ps.setLong(1, planId); ps.setLong(2, gymId); val rs = ps.executeQuery()
            if (!rs.next() || !rs.getBoolean("is_active")) throw ApiException(404, "plan not found in this gym")
            Plan(price = rs.getLong("price_toman"), days = rs.getInt("duration_days"),
                sessions = rs.getObject("total_sessions") as Int?, hours = rs.getString("allowed_hours"),
                multiBranch = rs.getBoolean("multi_branch"))
        }
        // gym must be approved and not fee-disabled
        val gym = c.prepareStatement("SELECT status, fee_override_percent, fee_disabled FROM gyms WHERE id=?").use { ps ->
            ps.setLong(1, gymId); val rs = ps.executeQuery()
            if (!rs.next() || rs.getString("status") != "APPROVED") throw ApiException(403, "gym not approved")
            Triple(rs.getString("status"), rs.getObject("fee_override_percent") as Double?, rs.getBoolean("fee_disabled"))
        }
        // resolve platform fee policy (server-side, never client input)
        val defaultPct = c.prepareStatement("SELECT setting_value FROM platform_settings WHERE setting_key='platform.service_fee_percent'").use { ps ->
            val rs = ps.executeQuery(); if (rs.next()) rs.getString("setting_value").toDouble() else 5.0
        }
        val policy = PlatformFeePolicy(
            defaultPercent = defaultPct,
            gymOverridePercent = gym.second,
            disabled = gym.third,
        )
        val feeKind = if (isFirst) ir.gymecosystem.shared.FeeKind.FIRST_REGISTRATION else ir.gymecosystem.shared.FeeKind.RENEWAL
        val breakdown = policy.calculate(Money(plan.price), feeKind)

        // member record
        val memberId = ensureMember(c, userId, gymId)

        // membership
        val today = LocalDate.now()
        val end = if (plan.days > 0) today.plusDays(plan.days.toLong()) else today
        c.prepareStatement("""INSERT INTO memberships(gym_id, member_id, plan_id, starts_at, ends_at, sessions_total, allowed_hours, multi_branch)
                              VALUES(?,?,?,?,?,?,?,?)""").use { ps ->
            ps.setLong(1, gymId); ps.setLong(2, memberId); ps.setLong(3, planId)
            ps.setDate(4, SqlDate.valueOf(today)); ps.setDate(5, SqlDate.valueOf(end))
            if (plan.sessions == null) ps.setNull(6, java.sql.Types.INTEGER) else ps.setInt(6, plan.sessions!!)
            ps.setString(7, plan.hours); ps.setBoolean(8, plan.multiBranch); ps.executeUpdate()
        }
        val membershipId = lastId(c)
        // purchase extends an ACTIVE membership instead of stacking parallel ones? Phase 1: stacking allowed (sessions merge is a later feature).

        // payment
        c.prepareStatement("""INSERT INTO payments(gym_id, payer_user_id, kind, ref_id, tuition_toman, platform_fee_toman,
                              discount_toman, total_toman, method, idempotency_key, status, paid_at)
                              VALUES(?,?,?,?,?,?,?,?,?,?,?,?)""").use { ps ->
            ps.setLong(1, gymId); ps.setLong(2, userId); ps.setString(3, "MEMBERSHIP"); ps.setLong(4, membershipId)
            ps.setLong(5, breakdown.tuition.amountToman); ps.setLong(6, breakdown.platformFee.amountToman)
            ps.setLong(7, breakdown.discount.amountToman); ps.setLong(8, breakdown.payable.amountToman)
            ps.setString(9, method)
            if (idempotencyKey == null) ps.setNull(10, java.sql.Types.VARCHAR) else ps.setString(10, idempotencyKey)
            ps.setString(11, "PAID"); ps.setTimestamp(12, Timestamp.from(Instant.now())); ps.executeUpdate()
        }
        val paymentId = lastId(c)

        // balanced ledger lines
        val cashAccount = if (method == "CASH") "CASH" else "ONLINE_GATEWAY"
        ledger(c, gymId, paymentId, cashAccount, "DEBIT", breakdown.payable.amountToman, "member $memberId")
        ledger(c, gymId, paymentId, "GYM_REVENUE", "CREDIT", breakdown.tuition.amountToman, null)
        if (breakdown.platformFee.amountToman > 0)
            ledger(c, null, paymentId, "PLATFORM_FEE_REVENUE", "CREDIT", breakdown.platformFee.amountToman, "gym $gymId")

        audit(c, gymId, userId, "MEMBERSHIP_PURCHASE", "membership", membershipId,
            "plan=$planId fee=${breakdown.platformFee.amountToman}")
        PurchaseResult(paymentId, membershipId, breakdown.tuition.amountToman,
            breakdown.platformFee.amountToman, breakdown.payable.amountToman)
    }

    data class CheckInResult(val allowed: Boolean, val reason: String, val membershipId: Long?,
                             val daysLeft: Long?, val sessionsLeft: Int?)

    /** QR check-in with all eligibility rules enforced server-side. */
    fun checkIn(gymId: Long, qrToken: String, now: Instant = Instant.now()): CheckInResult = db.withTx { c ->
        val member = c.prepareStatement("SELECT id, is_blocked FROM members WHERE qr_token=? AND gym_id=?").use { ps ->
            ps.setString(1, qrToken); ps.setLong(2, gymId); val rs = ps.executeQuery()
            if (!rs.next()) return@withTx CheckInResult(false, "member not found in this gym", null, null, null)
            if (rs.getBoolean("is_blocked")) return@withTx CheckInResult(false, "member is blocked", null, null, null)
            rs.getLong("id")
        }
        val m = c.prepareStatement(
            """SELECT id, ends_at, sessions_total, sessions_used, allowed_hours, status FROM memberships
               WHERE gym_id=? AND member_id=? AND status='ACTIVE' ORDER BY id DESC LIMIT 1""").use { ps ->
            ps.setLong(1, gymId); ps.setLong(2, member); val rs = ps.executeQuery()
            if (!rs.next()) return@withTx CheckInResult(false, "no active membership", null, null, null)
            MembershipRow(rs.getLong("id"), rs.getDate("ends_at").toLocalDate(),
                rs.getObject("sessions_total") as Int?, rs.getInt("sessions_used"), rs.getString("allowed_hours"), rs.getString("status"))
        }
        // time credit
        val daysLeft = java.time.temporal.ChronoUnit.DAYS.between(LocalDate.now(), m.endsAt)
        if (daysLeft < 0) return@withTx CheckInResult(false, "membership expired", m.id, daysLeft, null)
        // session credit
        var sessionsLeft: Int? = null
        if (m.sessionsTotal != null) {
            sessionsLeft = m.sessionsTotal - m.sessionsUsed
            if (sessionsLeft <= 0) return@withTx CheckInResult(false, "no sessions left", m.id, daysLeft, sessionsLeft)
        }
        // allowed hours
        if (m.allowedHours != null) {
            val range = m.allowedHours!!.split("-")
            val t = LocalTime.now()
            val from = LocalTime.parse(range[0]); val to = LocalTime.parse(range[1])
            if (t < from || t > to) return@withTx CheckInResult(false, "outside allowed hours ${m.allowedHours}", m.id, daysLeft, sessionsLeft)
        }
        // open visit? reject double check-in
        val open = c.prepareStatement(
            "SELECT COUNT(*) FROM attendance WHERE gym_id=? AND member_id=? AND check_out IS NULL").use { ps ->
            ps.setLong(1, gymId); ps.setLong(2, member); val rs = ps.executeQuery(); rs.next(); rs.getInt(1)
        }
        if (open > 0) return@withTx CheckInResult(false, "already checked in", m.id, daysLeft, sessionsLeft)
        // record
        c.prepareStatement("INSERT INTO attendance(gym_id, member_id, check_in, entry_method) VALUES(?,?,?,?)").use { ps ->
            ps.setLong(1, gymId); ps.setLong(2, member); ps.setTimestamp(3, Timestamp.from(now)); ps.setString(4, "QR"); ps.executeUpdate()
        }
        if (m.sessionsTotal != null) {
            c.prepareStatement("UPDATE memberships SET sessions_used=sessions_used+1 WHERE id=?").use { ps ->
                ps.setLong(1, m.id); ps.executeUpdate()
            }
            c.prepareStatement("INSERT INTO membership_sessions(gym_id, membership_id) VALUES(?,?)").use { ps ->
                ps.setLong(1, gymId); ps.setLong(2, m.id); ps.executeUpdate()
            }
            sessionsLeft = sessionsLeft!! - 1
        }
        audit(c, gymId, null, "CHECK_IN", "member", member, null)
        CheckInResult(true, "ok", m.id, daysLeft, sessionsLeft)
    }

    data class Plan(val price: Long, val days: Int, val sessions: Int?, val hours: String?, val multiBranch: Boolean)
    data class MembershipRow(val id: Long, val endsAt: LocalDate, val sessionsTotal: Int?,
                             val sessionsUsed: Int, val allowedHours: String?, val status: String)

    private fun ensureMember(c: Connection, userId: Long, gymId: Long): Long {
        c.prepareStatement("SELECT id FROM members WHERE gym_id=? AND user_id=?").use { ps ->
            ps.setLong(1, gymId); ps.setLong(2, userId); val rs = ps.executeQuery()
            if (rs.next()) return rs.getLong("id")
        }
        c.prepareStatement("INSERT INTO members(gym_id, user_id, qr_token) VALUES(?,?,?)").use { ps ->
            ps.setLong(1, gymId); ps.setLong(2, userId); ps.setString(3, Auth.randomToken() + Auth.randomToken()); ps.executeUpdate()
        }
        return lastId(c)
    }

    private fun ledger(c: Connection, gymId: Long?, paymentId: Long, account: String,
                       dir: String, amount: Long, memo: String?) {
        c.prepareStatement("INSERT INTO ledger_entries(gym_id, payment_id, account, direction, amount_toman, memo) VALUES(?,?,?,?,?,?)").use { ps ->
            if (gymId == null) ps.setNull(1, java.sql.Types.BIGINT) else ps.setLong(1, gymId)
            ps.setLong(2, paymentId); ps.setString(3, account); ps.setString(4, dir); ps.setLong(5, amount)
            ps.setString(6, memo); ps.executeUpdate()
        }
    }

    private fun audit(c: Connection, gymId: Long?, actor: Long?, action: String,
                      entity: String, entityId: Long?, detail: String?) {
        c.prepareStatement("INSERT INTO audit_logs(gym_id, actor_user_id, action, entity, entity_id, detail) VALUES(?,?,?,?,?,?)").use { ps ->
            if (gymId == null) ps.setNull(1, java.sql.Types.BIGINT) else ps.setLong(1, gymId)
            if (actor == null) ps.setNull(2, java.sql.Types.BIGINT) else ps.setLong(2, actor)
            ps.setString(3, action); ps.setString(4, entity)
            if (entityId == null) ps.setNull(5, java.sql.Types.BIGINT) else ps.setLong(5, entityId)
            ps.setString(6, detail); ps.executeUpdate()
        }
    }

    companion object {
        fun lastId(c: Connection): Long =
            c.createStatement().use { st ->
                val rs = st.executeQuery("SELECT LASTVAL()"); rs.next(); rs.getLong(1)
            }
    }
}

class ApiException(val status: Int, message: String) : RuntimeException(message)
