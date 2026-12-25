package dev.runner.api

import dev.runner.App
import dev.runner.run.APPLICATION_LOG
import dev.runner.run.InvalidRequest
import dev.runner.run.NotFound
import dev.runner.run.Run
import dev.runner.run.RunEvent
import dev.runner.run.RunLog
import dev.runner.run.TESTS_LOG
import dev.runner.run.isBelow
import dev.runner.store.RunFilter
import io.ktor.http.ContentDisposition
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.server.request.receive
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytesWriter
import io.ktor.server.response.respondFile
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.utils.io.writeStringUtf8
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.ChannelResult
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.time.Duration.Companion.seconds

private val PICTURES = setOf("png", "jpg", "jpeg", "webp", "gif")

fun Route.runRoutes(app: App) {
    get("/runs") {
        val query = call.request.queryParameters
        val runs = app.runs.list(RunFilter(query.number("project"), query["tests"], query["branch"], query.number("days")?.toInt()))
        val counts = app.runs.counts(runs.map { it.id })
        call.respond(runs.map { it.toMessage(counts[it.id]) })
    }
    post("/runs") { call.respond(HttpStatusCode.Created, message(app, app.queue.submit(call.receive()))) }
    get("/runs/compare") {
        val query = call.request.queryParameters
        val (a, b) = listOf("a", "b").map { name -> query.number(name)?.let(app.runs::get) ?: throw NotFound("Run") }
        call.respond(app.runs.compare(a.id, b.id))
    }
    get("/runs/{id}") { call.respond(message(app, run(app))) }
    get("/runs/{id}/results") { call.respond(app.runs.results(run(app).id).map { it.toMessage() }) }
    get("/runs/{id}/log") {
        val run = run(app)
        val source = call.request.queryParameters["source"]
        if (source != TESTS_LOG && source != APPLICATION_LOG) throw InvalidRequest("The log is tests or application.")
        val (from, lines) = withContext(Dispatchers.IO) { RunLog.tail(folder(app, run), source) }
        call.respond(LogMessage(from, lines))
    }
    get("/runs/{id}/events") {
        val events = app.queue.events(run(app).id)
        call.response.header(HttpHeaders.CacheControl, "no-store")
        call.respondBytesWriter(ContentType.Text.EventStream) { send(events) { writeStringUtf8(it); flush() } }
    }
    post("/runs/{id}/stop") {
        app.queue.stop(run(app).id)
        call.respond(HttpStatusCode.NoContent)
    }
    get("/runs/{id}/files/{path...}") {
        val files = folder(app, run(app)).resolve("files")
        val file = files.resolve(call.parameters.getAll("path").orEmpty().joinToString("/")).normalize()
        if (!file.startsWith(files) || !file.isRegularFile() || !isBelow(file, files)) throw NotFound("File")
        // A page among the files must not run here, where it could use Runner.
        if (file.extension.lowercase() !in PICTURES) {
            call.response.header(HttpHeaders.ContentDisposition, ContentDisposition.Attachment.withParameter(ContentDisposition.Parameters.FileName, file.name).toString())
        }
        call.respondFile(file.toFile())
    }
}

private fun Parameters.number(name: String): Long? = this[name]?.let { it.toLongOrNull() ?: throw InvalidRequest("\"$name\" must be a number.") }
private fun RoutingContext.run(app: App): Run = call.parameters["id"]?.toLongOrNull()?.let(app.runs::get) ?: throw NotFound("Run")
private fun folder(app: App, run: Run): Path = app.home.resolve("runs/${run.id}")
private fun message(app: App, run: Run) = run.toMessage(app.runs.counts(listOf(run.id))[run.id])

/** Writes server-sent events. A comment now and then shows that the page is still there. */
@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
private suspend fun send(events: Flow<RunEvent>, write: suspend (String) -> Unit) = coroutineScope {
    val channel = events.produceIn(this)
    write(": open\n\n")
    while (true) {
        val next = select<ChannelResult<RunEvent>?> {
            channel.onReceiveCatching { it }
            onTimeout(15.seconds) { null }
        }
        if (next == null) { write(": still here\n\n"); continue }
        val (name, data) = (next.getOrNull() ?: break).toMessage()
        write("event: $name\ndata: $data\n\n")
    }
}
