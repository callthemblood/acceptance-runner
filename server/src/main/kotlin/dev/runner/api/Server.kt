package dev.runner.api

import dev.runner.App
import dev.runner.config.ConfigChanged
import dev.runner.config.InvalidConfig
import dev.runner.git.GitException
import dev.runner.run.CommandsNotApproved
import dev.runner.run.ConfirmationRequired
import dev.runner.run.InvalidRequest
import dev.runner.run.NotFound
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.http.content.staticResources
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.respond
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory

val JSON = Json { encodeDefaults = true; ignoreUnknownKeys = true }

fun Application.runner(app: App, port: Int) {
    install(ContentNegotiation) { json(JSON) }
    install(localOnly(port))
    install(StatusPages) {
        exception<NotFound> { call, e -> call.respond(HttpStatusCode.NotFound, Problem("not_found", e.message!!)) }
        exception<InvalidRequest> { call, e -> call.respond(HttpStatusCode.BadRequest, Problem("invalid_request", e.message!!)) }
        exception<BadRequestException> { call, _ -> call.respond(HttpStatusCode.BadRequest, Problem("invalid_request", "The request cannot be read.")) }
        exception<GitException> { call, e -> call.respond(HttpStatusCode.BadGateway, Problem("git", e.message!!)) }
        exception<CommandsNotApproved> { call, e -> call.respond(HttpStatusCode.Conflict, CommandsProblem("commands_not_approved", e.message!!, e.commands, e.hash)) }
        exception<ConfirmationRequired> { call, e -> call.respond(HttpStatusCode.Conflict, Problem("confirmation_required", e.message!!)) }
        exception<ConfigChanged> { call, e -> call.respond(HttpStatusCode.Conflict, ChangedProblem("config_changed", e.message!!, e.current.text, e.current.hash)) }
        exception<InvalidConfig> { call, e -> call.respond(HttpStatusCode.UnprocessableEntity, InvalidProblem("invalid_config", e.message!!, e.errors.map { it.toMessage() })) }
        exception<Throwable> { call, e ->
            LOG.error("A request failed", e)
            call.respond(HttpStatusCode.InternalServerError, Problem("failed", "Runner failed: ${e.message ?: e.javaClass.simpleName}"))
        }
    }
    routing {
        route("/api") {
            projectRoutes(app)
            setupRoutes(app)
            runRoutes(app)
            route("{...}") { handle { throw NotFound("Address") } }
        }
        // Addresses such as /history belong to the interface, which reads them itself.
        staticResources("/", "web") { default("index.html") }
    }
}

private val LOG = LoggerFactory.getLogger("dev.runner.api")
