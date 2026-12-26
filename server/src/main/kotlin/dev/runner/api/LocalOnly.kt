package dev.runner.api

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.request.contentType
import io.ktor.server.request.httpMethod
import io.ktor.server.response.header
import io.ktor.server.response.respond

/**
 * Runner starts commands on this computer, so only its own page may use it.
 * Host stops other sites that point their name at 127.0.0.1. Origin and the content type stop their forms and scripts.
 */
fun localOnly(port: Int) = createApplicationPlugin("LocalOnly") {
    val hosts = setOf("127.0.0.1:$port", "localhost:$port")
    val origins = hosts.map { "http://$it" }.toSet()
    suspend fun ApplicationCall.refuse(status: HttpStatusCode, message: String) = respond(status, Problem("refused", message))

    onCall { call ->
        call.response.header("X-Frame-Options", "DENY")
        call.response.header("X-Content-Type-Options", "nosniff")
        val origin = call.request.headers[HttpHeaders.Origin]
        val changes = call.request.httpMethod !in setOf(HttpMethod.Get, HttpMethod.Head)
        when {
            call.request.headers[HttpHeaders.Host] !in hosts -> call.refuse(HttpStatusCode.Forbidden, "Open Runner at http://127.0.0.1:$port.")
            origin != null && origin !in origins -> call.refuse(HttpStatusCode.Forbidden, "Other sites cannot use Runner.")
            changes && !call.request.contentType().match(ContentType.Application.Json) -> call.refuse(HttpStatusCode.UnsupportedMediaType, "Send the request as JSON.")
        }
    }
}
