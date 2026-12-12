package ir.gymecosystem.backend

import io.ktor.serialization.jackson.*
import io.ktor.server.application.*
import io.ktor.server.plugins.contentnegotiation.*

fun Application.configureSerialization() {
    if (pluginOrNull(io.ktor.server.plugins.contentnegotiation.ContentNegotiation) != null) return
    install(ContentNegotiation) { register(io.ktor.http.ContentType.Application.Json, JacksonConverter()) }
}
