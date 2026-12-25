package dev.runner.api

import dev.runner.App
import dev.runner.config.ConfigFile
import dev.runner.config.ConfigText
import dev.runner.config.ParseResult
import dev.runner.config.commands
import dev.runner.config.commandsHash
import dev.runner.run.CommandsNotApproved
import dev.runner.run.InvalidRequest
import dev.runner.run.NotFound
import dev.runner.scan.FolderScanner
import dev.runner.store.Project
import dev.runner.store.delete
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException
import java.nio.file.Path
import java.util.UUID
import kotlin.io.path.isDirectory
import kotlin.io.path.name

fun Route.projectRoutes(app: App) {
    get("/projects") { call.respond(app.projects.list()) }
    post("/projects") { call.respond(add(app, call.receive<AddProject>().configPath)) }

    get("/projects/{id}/config") {
        val project = project(app)
        call.respond(read(project).also { rename(app, project, it) }.toMessage())
    }
    put("/projects/{id}/config") {
        val project = project(app)
        val (text, baseHash) = call.receive<SaveConfig>()
        read(project)
        call.respond(ConfigFile(Path.of(project.configPath)).save(text, baseHash).also { rename(app, project, it) }.toMessage())
    }
    post("/projects/{id}/commands/approve") {
        val project = project(app)
        val config = read(project).valid()
        // The user approved what the page showed. If the file has changed since, they must see the new commands.
        if (call.receive<Approve>().hash != config.commandsHash()) throw CommandsNotApproved(config.commands(), config.commandsHash())
        app.projects.approve(project.id, config.commandsHash())
        call.respond(HttpStatusCode.NoContent)
    }

    get("/projects/{id}/repos/{repo}/branches") {
        val url = repoUrl(app)
        app.git.fetch(url)
        call.respond(app.git.branches(url).map { it.toMessage() })
    }
    post("/projects/{id}/repos/{repo}/scan") {
        val url = repoUrl(app)
        val branch = call.receive<ScanFolders>().branch
        app.git.fetch(url)
        val copy = app.home.resolve("work/scan-${UUID.randomUUID()}")
        val found = withContext(Dispatchers.IO) {
            try {
                app.git.checkout(url, app.git.resolve(url, branch), copy)
                FolderScanner().scan(copy, call.parameters["repo"]!!)
            } finally {
                delete(copy)
            }
        }
        call.respond(found.map { it.toMessage() })
    }
    get("/projects/{id}/flaky") { call.respond(app.runs.flaky(project(app).id)) }
}

private fun RoutingContext.project(app: App): Project =
    call.parameters["id"]?.toLongOrNull()?.let(app.projects::get) ?: throw NotFound("Project")

private fun RoutingContext.repoUrl(app: App): String =
    read(project(app)).valid().repos[call.parameters["repo"]]?.url ?: throw NotFound("Repository")

private fun read(project: Project): ConfigText = try {
    ConfigFile(Path.of(project.configPath)).read()
} catch (_: IOException) {
    throw NotFound("The file ${project.configPath} was")
}

private fun rename(app: App, project: Project, text: ConfigText) {
    val name = (text.parsed as? ParseResult.Ok)?.config?.project ?: return
    if (name != project.name) app.projects.rename(project.id, name)
}

private fun add(app: App, given: String): Project {
    val typed = if (given.startsWith("~/")) System.getProperty("user.home") + given.drop(1) else given
    if (!typed.startsWith("/")) throw InvalidRequest("Give the full path to runner.yaml.")
    val path = Path.of(typed).normalize().let { if (it.isDirectory()) it.resolve("runner.yaml") else it }
    if (path.parent?.isDirectory() != true) throw InvalidRequest("There is no folder ${path.parent}.")
    val folderName = path.parent.name.ifEmpty { "Project" }
    val file = ConfigFile(path)
    return try {
        file.createIfMissing("project: ${JsonPrimitive(folderName)}\nrepos:\nfolders:\n")
        app.projects.add(path, (file.read().parsed as? ParseResult.Ok)?.config?.project ?: folderName)
    } catch (e: IOException) {
        throw InvalidRequest("The file $path cannot be used: ${e.message}")
    }
}
