package ir.gymecosystem.backend

import org.flywaydb.core.Flyway
import java.sql.Connection
import java.sql.DriverManager

/**
 * Thin JDBC facade (we keep dependency surface small in Phase 1; Exposed can
 * replace repositories later without touching the endpoints).
 * H2 in dev, PostgreSQL in prod — both run the same Flyway SQL.
 */
class Database(private val conn: Connection) {
    companion object {
        fun init(): Database {
            val url = System.getenv("GYMEC_DB_URL") ?: "jdbc:h2:file:./data/gymec;MODE=PostgreSQL;DB_CLOSE_DELAY=-1"
            val user = System.getenv("GYMEC_DB_USER") ?: "sa"
            val pass = System.getenv("GYMEC_DB_PASS") ?: ""
            Flyway.configure().dataSource(url, user, pass).load().migrate()
            return Database(DriverManager.getConnection(url, user, pass))
        }
    }

    fun <T> withTx(block: (Connection) -> T): T {
        val c = conn
        val wasAuto = c.autoCommit
        c.autoCommit = false
        try {
            val r = block(c)
            c.commit()
            return r
        } catch (e: Throwable) {
            c.rollback(); throw e
        } finally { c.autoCommit = wasAuto }
    }

    fun <T> query(block: (Connection) -> T): T = block(conn)
}
