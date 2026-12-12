package ir.gymecosystem.backend

import io.ktor.server.application.*
import io.ktor.server.engine.*
import io.ktor.server.netty.*

fun main() {
    embeddedServer(Netty, port = 8080) { module() }.start(wait = true)
}

/** Production/dev wiring: real DB + console SMS provider. Tests wire their own. */
fun Application.module() {
    val db = Database.init()
    configureSerialization()
    configureRouting(db)
}
