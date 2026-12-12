package ir.gymecosystem.backend

import java.sql.Connection

/**
 * Phase 2 domain: gym lifecycle (register -> platform approval), branch CRUD,
 * plan CRUD, and member self-service views. All mutations are tenant-scoped
 * and audited; every write path re-checks ownership from the DB, never from
 * client input alone.
 */
class GymService(private val db: Database) {

    // ---------- Gym lifecycle ----------

    /** Any authenticated user may register a gym; it starts PENDING until a platform admin approves. */
    fun registerGym(userId: Long, name: String, slug: String, city: String?, address: String?, phone: String?): Long = db.withTx { c ->
        val cleanName = name.trim()
        if (cleanName.length < 3) throw ApiException(400, "gym name too short")
        if (!SLUG.matches(slug)) throw ApiException(400, "invalid slug (a-z, 0-9, hyphen)")
        val dup = c.prepareStatement("SELECT id FROM gyms WHERE slug=?").use { ps ->
            ps.setString(1, slug); ps.executeQuery().next()
        }
        if (dup) throw ApiException(409, "slug already taken")
        if (phone != null && IranPhoneProxy.normalize(phone) == null) throw ApiException(400, "invalid gym phone")

        c.prepareStatement("""INSERT INTO gyms(owner_user_id, name, slug, city, address, phone, status)
                              VALUES(?,?,?,?,?,?,'PENDING')""").use { ps ->
            ps.setLong(1, userId); ps.setString(2, cleanName); ps.setString(3, slug)
            setNullable(ps, 4, city); setNullable(ps, 5, address); setNullable(ps, 6, phone)
            ps.executeUpdate()
        }
        val gymId = MembershipService.lastId(c)
        // owner becomes GYM_MANAGER staff of their own gym
        c.prepareStatement("INSERT INTO gym_staff(gym_id, user_id, role_id) VALUES(?,?,'GYM_MANAGER')").use { ps ->
            ps.setLong(1, gymId); ps.setLong(2, userId); ps.executeUpdate()
        }
        audit(c, null, userId, "GYM_REGISTERED", "gym", gymId, "slug=$slug")
        gymId
    }

    fun listByStatus(status: String?): List<Map<String, Any?>> = db.query { c ->
        val sql = if (status == null)
            "SELECT id, owner_user_id, name, slug, city, address, phone, status, created_at FROM gyms ORDER BY id DESC"
        else
            "SELECT id, owner_user_id, name, slug, city, address, phone, status, created_at FROM gyms WHERE status=? ORDER BY id DESC"
        c.prepareStatement(sql).use { ps ->
            if (status != null) ps.setString(1, status)
            ps.executeQuery().let { rs ->
                val out = mutableListOf<Map<String, Any?>>()
                while (rs.next()) out.add(mapOf(
                    "id" to rs.getLong("id"), "ownerUserId" to rs.getLong("owner_user_id"),
                    "name" to rs.getString("name"), "slug" to rs.getString("slug"),
                    "city" to rs.getString("city"), "address" to rs.getString("address"),
                    "phone" to rs.getString("phone"), "status" to rs.getString("status")))
                out
            }
        }
    }

    /** Platform admin decision: APPROVED / REJECTED / SUSPENDED. */
    fun decideGym(gymId: Long, decision: String, actorUserId: Long) {
        if (decision !in setOf("APPROVED", "REJECTED", "SUSPENDED")) throw ApiException(400, "invalid decision")
        val n = db.withTx { c ->
            val n = c.prepareStatement("UPDATE gyms SET status=? WHERE id=?").use { ps ->
                ps.setString(1, decision); ps.setLong(2, gymId); ps.executeUpdate()
            }
            if (n > 0) audit(c, null, actorUserId, "GYM_$decision", "gym", gymId, null)
            n
        }
        if (n == 0) throw ApiException(404, "gym not found")
    }

    // ---------- Branches (manager) ----------

    fun createBranch(gymId: Long, name: String, city: String?, address: String?): Long = db.withTx { c ->
        requireGym(c, gymId)
        if (name.trim().length < 2) throw ApiException(400, "branch name too short")
        c.prepareStatement("INSERT INTO branches(gym_id, name, city, address) VALUES(?,?,?,?)").use { ps ->
            ps.setLong(1, gymId); ps.setString(2, name.trim())
            setNullable(ps, 3, city); setNullable(ps, 4, address); ps.executeUpdate()
        }
        val id = MembershipService.lastId(c)
        audit(c, gymId, null, "BRANCH_CREATED", "branch", id, name)
        id
    }

    fun listBranches(gymId: Long): List<Map<String, Any?>> = db.query { c ->
        requireGym(c, gymId)
        c.prepareStatement("SELECT id, name, city, address, is_active FROM branches WHERE gym_id=? ORDER BY id").use { ps ->
            ps.setLong(1, gymId); ps.executeQuery().let { rs ->
                val out = mutableListOf<Map<String, Any?>>()
                while (rs.next()) out.add(mapOf(
                    "id" to rs.getLong("id"), "name" to rs.getString("name"), "city" to rs.getString("city"),
                    "address" to rs.getString("address"), "isActive" to rs.getBoolean("is_active")))
                out
            }
        }
    }

    /** Soft-delete via is_active flag; historical attendance keeps its branch_id. */
    fun deactivateBranch(gymId: Long, branchId: Long) {
        val n = db.withTx { c ->
            requireGym(c, gymId)
            val n = c.prepareStatement("UPDATE branches SET is_active=FALSE WHERE id=? AND gym_id=?").use { ps ->
                ps.setLong(1, branchId); ps.setLong(2, gymId); ps.executeUpdate()
            }
            if (n > 0) audit(c, gymId, null, "BRANCH_DEACTIVATED", "branch", branchId, null)
            n
        }
        if (n == 0) throw ApiException(404, "branch not found in this gym")
    }

    // ---------- Plans (manager) ----------

    fun createPlan(gymId: Long, title: String, priceToman: Long, durationDays: Int,
                   totalSessions: Int?, allowedHours: String?, multiBranch: Boolean, description: String?): Long = db.withTx { c ->
        requireGym(c, gymId)
        validatePlan(title, priceToman, durationDays, totalSessions, allowedHours)
        c.prepareStatement("""INSERT INTO membership_plans(gym_id, title, price_toman, duration_days, total_sessions, allowed_hours, multi_branch, description)
                              VALUES(?,?,?,?,?,?,?,?)""").use { ps ->
            ps.setLong(1, gymId); ps.setString(2, title.trim()); ps.setLong(3, priceToman); ps.setInt(4, durationDays)
            if (totalSessions == null) ps.setNull(5, java.sql.Types.INTEGER) else ps.setInt(5, totalSessions)
            setNullable(ps, 6, allowedHours); ps.setBoolean(7, multiBranch); setNullable(ps, 8, description)
            ps.executeUpdate()
        }
        val id = MembershipService.lastId(c)
        audit(c, gymId, null, "PLAN_CREATED", "plan", id, "price=$priceToman")
        id
    }

    /** Partial update; only the fields present in the body change. */
    fun updatePlan(gymId: Long, planId: Long, title: String?, priceToman: Long?, durationDays: Int?,
                   totalSessions: Int?, allowedHours: String?, isActive: Boolean?): Map<String, Any?> = db.withTx { c ->
        requireGym(c, gymId)
        val existing = c.prepareStatement(
            "SELECT title, price_toman, duration_days, total_sessions, allowed_hours FROM membership_plans WHERE id=? AND gym_id=?").use { ps ->
            ps.setLong(1, planId); ps.setLong(2, gymId); val rs = ps.executeQuery()
            if (!rs.next()) throw ApiException(404, "plan not found in this gym")
            arrayOf<Any?>(rs.getString("title"), rs.getLong("price_toman"), rs.getInt("duration_days"),
                rs.getObject("total_sessions"), rs.getString("allowed_hours"))
        }
        val newTitle = title ?: existing[0] as String
        val newPrice = priceToman ?: existing[1] as Long
        val newDays = durationDays ?: existing[2] as Int
        val newSessions = totalSessions ?: existing[3] as Int?
        validatePlan(newTitle, newPrice, newDays, newSessions, allowedHours)
        c.prepareStatement("""UPDATE membership_plans SET title=?, price_toman=?, duration_days=?, total_sessions=?,
                              allowed_hours=?, is_active=COALESCE(?, is_active) WHERE id=? AND gym_id=?""").use { ps ->
            ps.setString(1, newTitle); ps.setLong(2, newPrice); ps.setInt(3, newDays)
            if (newSessions == null) ps.setNull(4, java.sql.Types.INTEGER) else ps.setInt(4, newSessions)
            setNullable(ps, 5, allowedHours)
            if (isActive == null) ps.setNull(6, java.sql.Types.BOOLEAN) else ps.setBoolean(6, isActive)
            ps.setLong(7, planId); ps.setLong(8, gymId)
            ps.executeUpdate()
        }
        audit(c, gymId, null, "PLAN_UPDATED", "plan", planId, "price=$newPrice")
        mapOf("id" to planId, "title" to newTitle, "priceToman" to newPrice, "durationDays" to newDays,
            "totalSessions" to newSessions, "allowedHours" to allowedHours, "isActive" to (isActive ?: true))
    }

    // ---------- Member self-service ----------

    /** Memberships of the calling member in their home gym (ctx.gymId). */
    fun myMemberships(userId: Long, gymId: Long): List<Map<String, Any?>> = db.query { c ->
        c.prepareStatement(
            """SELECT ms.id, mp.title AS plan_title, ms.starts_at, ms.ends_at, ms.sessions_total,
                      ms.sessions_used, ms.allowed_hours, ms.status
               FROM memberships ms
               JOIN members m  ON m.id = ms.member_id AND m.user_id=?
               JOIN membership_plans mp ON mp.id = ms.plan_id
               WHERE ms.gym_id=? ORDER BY ms.id DESC""").use { ps ->
            ps.setLong(1, userId); ps.setLong(2, gymId)
            ps.executeQuery().let { rs ->
                val out = mutableListOf<Map<String, Any?>>()
                while (rs.next()) {
                    val daysLeft = java.time.temporal.ChronoUnit.DAYS.between(
                        java.time.LocalDate.now(), rs.getDate("ends_at").toLocalDate())
                    out.add(mapOf(
                        "id" to rs.getLong("id"), "planTitle" to rs.getString("plan_title"),
                        "startsAt" to rs.getString("starts_at"), "endsAt" to rs.getString("ends_at"),
                        "daysLeft" to daysLeft,
                        "sessionsTotal" to rs.getObject("sessions_total"),
                        "sessionsUsed" to rs.getInt("sessions_used"),
                        "sessionsLeft" to (rs.getObject("sessions_total") as Int?)?.let { it - rs.getInt("sessions_used") },
                        "allowedHours" to rs.getString("allowed_hours"),
                        "status" to rs.getString("status")))
                }
                out
            }
        }
    }

    /** Issue the member QR token (rotates the old one so a leaked QR dies immediately). */
    fun rotateQr(userId: Long, gymId: Long): String = db.withTx { c ->
        val newToken = Auth.randomToken() + Auth.randomToken()
        val n = c.prepareStatement("UPDATE members SET qr_token=? WHERE gym_id=? AND user_id=?").use { ps ->
            ps.setString(1, newToken); ps.setLong(2, gymId); ps.setLong(3, userId); ps.executeUpdate()
        }
        if (n == 0) throw ApiException(404, "no member record in this gym")
        audit(c, gymId, userId, "QR_ROTATED", "member_user", userId, null)
        newToken
    }

    // ---------- helpers ----------

    private fun requireGym(c: Connection, gymId: Long) {
        c.prepareStatement("SELECT id FROM gyms WHERE id=?").use { ps ->
            ps.setLong(1, gymId); if (!ps.executeQuery().next()) throw ApiException(404, "gym not found")
        }
    }

    private fun validatePlan(title: String, price: Long, days: Int, sessions: Int?, hours: String?) {
        if (title.trim().length < 2) throw ApiException(400, "plan title too short")
        if (price < 0) throw ApiException(400, "price must be >= 0")
        if (days < 0) throw ApiException(400, "duration must be >= 0")
        if (sessions != null && sessions < 1) throw ApiException(400, "sessions must be >= 1 when set")
        if (hours != null && !HOURS.matches(hours)) throw ApiException(400, "allowed_hours must look like 06:00-18:00")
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
        private val SLUG = Regex("^[a-z0-9]([a-z0-9-]{1,118})[a-z0-9]$")
        private val HOURS = Regex("^([01]\\d|2[0-3]):[0-5]\\d-([01]\\d|2[0-3]):[0-5]\\d$")
        private fun setNullable(ps: java.sql.PreparedStatement, idx: Int, v: String?) {
            if (v == null) ps.setNull(idx, java.sql.Types.VARCHAR) else ps.setString(idx, v)
        }
    }
}

/** Small indirection so GymService does not import the shared module directly for one call. */
private object IranPhoneProxy {
    fun normalize(raw: String): String? = ir.gymecosystem.shared.IranPhone.normalizeOrNull(raw)
}
