package ir.gymecosystem.backend

import ir.gymecosystem.shared.IranPhone
import java.security.SecureRandom
import java.sql.Connection
import java.sql.Timestamp
import java.time.Instant

/** Provider-agnostic SMS interface; Iranian gateway adapters plug in here via env config. */
interface SmsProvider { fun sendOtp(phone: String, code: String) }

/** Dev provider: logs to console. Never used in production. */
class ConsoleSmsProvider : SmsProvider {
    override fun sendOtp(phone: String, code: String) { println("[SMS:DEV] otp for $phone -> $code") }
}

class AuthService(private val db: Database, private val sms: SmsProvider) {
    private val rng = SecureRandom()

    fun requestOtp(rawPhone: String): String? {
        val phone = IranPhone.normalizeOrNull(rawPhone) ?: return null
        val code = "%06d".format(rng.nextInt(1_000_000))
        val expires = Timestamp.from(Instant.now().plusSeconds(120))
        db.withTx { c ->
            c.prepareStatement("INSERT INTO otp_codes(phone, code_hash, expires_at) VALUES(?,?,?)").use { ps ->
                ps.setString(1, phone); ps.setString(2, Auth.sha256(code)); ps.setTimestamp(3, expires); ps.executeUpdate()
            }
        }
        sms.sendOtp(phone, code)
        return phone
    }

    /** Returns (userId, isNew) on success, null on wrong/expired code. */
    fun verifyOtp(rawPhone: String, code: String): Pair<Long, Boolean>? {
        val phone = IranPhone.normalizeOrNull(rawPhone) ?: return null
        return db.withTx { c ->
            val ok = c.prepareStatement(
                """SELECT id, code_hash, expires_at, consumed, attempts FROM otp_codes
                   WHERE phone=? AND consumed=FALSE ORDER BY id DESC LIMIT 1""").use { ps ->
                ps.setString(1, phone)
                val rs = ps.executeQuery()
                if (!rs.next()) return@withTx null
                val attempts = rs.getInt("attempts")
                if (rs.getTimestamp("expires_at").toInstant().isBefore(Instant.now())) return@withTx null
                if (attempts >= 3) return@withTx null
                if (rs.getString("code_hash") != Auth.sha256(code)) {
                    c.prepareStatement("UPDATE otp_codes SET attempts=? WHERE id=?").use { u ->
                        u.setInt(1, attempts + 1); u.setLong(2, rs.getLong("id")); u.executeUpdate()
                    }
                    return@withTx null
                }
                c.prepareStatement("UPDATE otp_codes SET consumed=TRUE WHERE id=?").use { u ->
                    u.setLong(1, rs.getLong("id")); u.executeUpdate()
                }
                true
            }
            if (!ok) return@withTx null
            // find or create user
            var uid: Long? = null
            c.prepareStatement("SELECT id FROM users WHERE phone=?").use { ps ->
                ps.setString(1, phone); val rs = ps.executeQuery()
                if (rs.next()) uid = rs.getLong("id")
            }
            var isNew = false
            if (uid == null) {
                isNew = true
                c.prepareStatement("INSERT INTO users(phone) VALUES(?)").use { ps ->
                    ps.setString(1, phone); ps.executeUpdate()
                }
                c.prepareStatement("SELECT id FROM users WHERE phone=?").use { ps ->
                    ps.setString(1, phone); val rs = ps.executeQuery(); rs.next(); uid = rs.getLong("id")
                }
            }
            Pair(uid!!, isNew)
        }
    }

    /** Role string for JWT: platform roles + one gym-scoped role set per membership. */
    fun rolesFor(userId: Long): Pair<String, Long?> = db.query { c ->
        val roles = mutableSetOf<String>()
        var gymId: Long? = null
        // staff roles (gym-scoped)
        c.prepareStatement(
            """SELECT gs.role_id, gs.gym_id FROM gym_staff gs JOIN gyms g ON g.id=gs.gym_id
               WHERE gs.user_id=? AND gs.is_active=TRUE AND g.status='APPROVED'""").use { ps ->
            ps.setLong(1, userId); val rs = ps.executeQuery()
            while (rs.next()) { roles.add(rs.getString("role_id")); gymId = rs.getLong("gym_id") }
        }
        // member role is additive with staff roles (a user can be member AND receptionist)
        c.prepareStatement("SELECT gym_id FROM members WHERE user_id=? AND is_blocked=FALSE LIMIT 1").use { ps ->
            ps.setLong(1, userId); val rs = ps.executeQuery()
            if (rs.next()) { roles.add("MEMBER"); if (gymId == null) gymId = rs.getLong("gym_id") }
        }
        c.prepareStatement("SELECT COUNT(*) FROM gyms WHERE owner_user_id=?").use { ps ->
            ps.setLong(1, userId); val rs = ps.executeQuery(); rs.next()
            if (rs.getInt(1) > 0) { roles.add("GYM_MANAGER"); if (gymId == null) gymId = ownerGymId(c, userId) }
        }
        // platform super admin bootstrap: first user flagged in settings (dev convenience)
        c.prepareStatement("SELECT setting_value FROM platform_settings WHERE setting_key='platform.super_admin_user'").use { ps ->
            val rs = ps.executeQuery()
            if (rs.next() && rs.getString("setting_value").toLong() == userId) roles.add("PLATFORM_ADMIN")
        }
        Pair(roles.joinToString(","), gymId)
    }

    private fun ownerGymId(c: Connection, userId: Long): Long? =
        c.prepareStatement("SELECT id FROM gyms WHERE owner_user_id=? ORDER BY id LIMIT 1").use { ps ->
            ps.setLong(1, userId); val rs = ps.executeQuery(); if (rs.next()) rs.getLong("id") else null
        }
}
