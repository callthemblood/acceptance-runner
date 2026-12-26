package dev.runner.api

import dev.runner.App
import dev.runner.config.ParseResult
import dev.runner.config.ProjectConfig
import dev.runner.run.APPLICATION_LOG
import dev.runner.run.BugReport
import dev.runner.run.InvalidRequest
import dev.runner.run.NotFound
import dev.runner.run.Run
import dev.runner.run.RunEvent
import dev.runner.run.RunLog
import dev.runner.run.RunStats
import dev.runner.run.TESTS_LOG
import dev.runner.run.changes
import dev.runner.run.isBelow
import dev.runner.run.relabel
import dev.runner.run.shareReport
import dev.runner.store.RunFilter
import dev.runner.tests.Selection
import dev.runner.tests.TestStatus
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
import io.ktor.server.response.respondOutputStream
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.utils.io.ClosedWriteChannelException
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
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.extension
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.time.Duration.Companion.seconds

private val PICTURES = setOf("png", "jpg", "jpeg", "webp", "gif")

fun Route.runRoutes(app: App) {
    get("/runs") {
        val query = call.request.queryParameters
        val runs = app.runs.list(RunFilter(query.number("project"), query["tests"], query["branch"], query.number("days")?.toInt()))
        val counts = app.runs.totals(runs.map { it.id })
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
        call.respondBytesWriter(ContentType.Text.EventStream) {
            // A closed page is the usual end, not an error.
            try { send(events) { writeStringUtf8(it); flush() } } catch (_: ClosedWriteChannelException) { }
        }
    }
    post("/runs/{id}/stop") {
        app.queue.stop(run(app).id)
        call.respond(HttpStatusCode.NoContent)
    }
    get("/runs/{id}/stats") {
        val run = run(app)
        // Chosen tests cannot be compared with a run of all of them.
        val previous = run.takeIf { it.selection is Selection.All }?.let(app.runs::lastComplete)?.let { it to app.runs.results(it.id) }
        call.respond(StatsMessage(RunStats.of(run, app.runs.results(run.id), app.runs.evidence(run.id), previous)))
    }
    get("/runs/{id}/bug-report") {
        val run = run(app)
        call.respond(BugReport.of(app.runs, run, config(app, run), call.request.queryParameters["test"]))
    }
    get("/runs/{id}/bug-report.zip") {
        val run = run(app); val files = folder(app, run).resolve("files")
        val failures = BugReport.of(app.runs, run, config(app, run), call.request.queryParameters["test"]).failures
        val kept = failures.flatMapIndexed { i, f ->
            f.attachments.map { files.resolve(it).normalize() }.filter { it.startsWith(files) && it.isRegularFile() && isBelow(it, files) }
                .mapIndexed { n, file -> (if (failures.size > 1) "${i + 1}/" else "") + (if (f.attachments.count { it.substringAfterLast('/') == file.name } > 1) "${n + 1}-" else "") + file.name to file }
        }
        if (kept.isEmpty()) throw NotFound("Attachment")
        call.response.header(HttpHeaders.ContentDisposition, ContentDisposition.Attachment.withParameter(ContentDisposition.Parameters.FileName, "run-${run.id}-attachments.zip").toString())
        call.respondOutputStream(ContentType.Application.Zip) {
            ZipOutputStream(this).use { zip -> for ((name, file) in kept) { zip.putNextEntry(ZipEntry(name)); Files.copy(file, zip); zip.closeEntry() } }
        }
    }
    get("/runs/{id}/changes") { val run = run(app); call.respond(changes(app.runs, app.git, run, config(app, run))) }
    get("/runs/{id}/report.html") {
        val run = run(app); val config = config(app, run); val results = app.runs.results(run.id)
        val project = app.projects.get(run.projectId)?.name ?: "Project"
        val bugs = if (results.any { it.result.status == TestStatus.FAILED }) BugReport.of(app.runs, run, config, null) else null
        val html = withContext(Dispatchers.IO) { shareReport(project, run, results, RunStats.of(run, results, app.runs.evidence(run.id), null), bugs, changes(app.runs, app.git, run, config), folder(app, run).resolve("files")) }
        val name = "${project.replace(Regex("[^A-Za-z0-9]+"), "-").trim('-').ifEmpty { "run" }}-run-${run.id}.html"
        call.response.header(HttpHeaders.ContentDisposition, ContentDisposition.Attachment.withParameter(ContentDisposition.Parameters.FileName, name).toString())
        call.respondText(html, ContentType.Text.Html)
    }
    post("/runs/{id}/relabel") {
        val run = run(app)
        call.respond(message(app, relabel(app.runs, run, config(app, run) ?: throw InvalidRequest("runner.yaml has an error."))))
    }
    post("/runs/{id}/repeat") {
        val run = run(app)
        val (failed, names, confirmed, times) = call.receive<Repeat>()
        call.respond(HttpStatusCode.Created, message(app, if (failed) app.queue.repeatFailed(run.id, confirmed) else app.queue.repeat(run.id, names, confirmed, times)))
    }
    post("/runs/{id}/trace") {
        val file = file(app, run(app), call.receive<ShowTrace>().path)
        if (file.extension != "zip") throw InvalidRequest("This file is not a trace.")
        app.traces.show(file)
        call.respond(HttpStatusCode.NoContent)
    }
    get("/runs/{id}/files/{path...}") {
        val file = file(app, run(app), call.parameters.getAll("path").orEmpty().joinToString("/"))
        // A page among the files must not run here, where it could use Runner.
        if (file.extension.lowercase() !in PICTURES) {
            call.response.header(HttpHeaders.ContentDisposition, ContentDisposition.Attachment.withParameter(ContentDisposition.Parameters.FileName, file.name).toString())
        }
        call.respondFile(file.toFile())
    }
}

private fun file(app: App, run: Run, path: String): Path {
    val files = folder(app, run).resolve("files")
    return files.resolve(path).normalize().also { if (!it.startsWith(files) || !it.isRegularFile() || !isBelow(it, files)) throw NotFound("File") }
}
private fun config(app: App, run: Run): ProjectConfig? = app.projects.get(run.projectId)?.let { (read(it).parsed as? ParseResult.Ok)?.config }

private fun Parameters.number(name: String): Long? = this[name]?.let { it.toLongOrNull() ?: throw InvalidRequest("\"$name\" must be a number.") }
private fun RoutingContext.run(app: App): Run = call.parameters["id"]?.toLongOrNull()?.let(app.runs::get) ?: throw NotFound("Run")
private fun folder(app: App, run: Run): Path = app.home.resolve("runs/${run.id}")
private fun message(app: App, run: Run) = run.toMessage(app.runs.totals(listOf(run.id))[run.id])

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
