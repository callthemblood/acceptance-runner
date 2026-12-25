package dev.runner.api

import dev.runner.App
import dev.runner.coverage.Code
import dev.runner.mobile.Device
import dev.runner.run.InvalidRequest
import dev.runner.run.NotFound
import dev.runner.scan.FolderScanner
import dev.runner.store.delete
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.nio.file.Path
import java.util.UUID
import kotlin.io.path.createDirectories
import kotlin.io.path.exists

@Serializable data class LookAt(val url: String, val branch: String? = null)
/** What Runner found in a repository that is not part of a project yet. */
@Serializable data class RepositoryMessage(val url: String, val name: String, val branch: String, val branches: List<String>, val folders: List<SuggestionMessage>,
    /** Compose files with the first port that is published for people, not for a database. */
    val compose: Map<String, Int?>, val startedByTests: Boolean)
@Serializable data class NewProject(val name: String, val text: String)
/** [kind]: `device` for phones, `project` for projects of the Playwright configuration, `name` for the list in runner.yaml. */
@Serializable data class Targets(val kind: String, val options: List<Device>)

fun Route.setupRoutes(app: App) {
    /** Reads a repository, so that a new project can be suggested. */
    post("/setup/repository") {
        val (given, branch) = call.receive<LookAt>()
        val url = given.trim().let { if (it.startsWith("~/")) System.getProperty("user.home") + it.drop(1) else it }
        if (url.isEmpty() || url.startsWith("-")) throw InvalidRequest("Give the address of a repository.")
        app.git.fetch(url)
        val branches = app.git.branches(url).map { it.name }.ifEmpty { throw InvalidRequest("The repository has no branches yet.") }
        val chosen = branch ?: app.git.defaultBranch(url)!!
        val sha = app.git.resolve(url, chosen)
        val name = url.trimEnd('/').removeSuffix(".git").split('/', ':').last().replace(Regex("[^A-Za-z0-9._-]"), "-").trimStart('.').ifEmpty { "repo" }
        val copy = app.home.resolve("work/scan-${UUID.randomUUID()}")
        val found = withContext(Dispatchers.IO) {
            try { app.git.checkout(url, sha, copy); FolderScanner().scan(copy, name) } finally { delete(copy) }
        }
        // For recognizing how the application starts.
        val files = app.git.files(url, sha)
        val compose = files.filter { file -> file.count { it == '/' } < 3 && Regex("""(compose|docker-compose)\.ya?ml""").matches(file.substringAfterLast('/')) }.take(5).associateWith { publishedPort(app.git.text(url, sha, it)) }
        val startedByTests = files.filter { Regex("""playwright\.config\.[cm]?[jt]s""").matches(it.substringAfterLast('/')) }.take(5).any { "webServer" in app.git.text(url, sha, it) }
        call.respond(RepositoryMessage(url, name, chosen, branches, found.map { it.toMessage() }, compose, startedByTests))
    }
    /** Saves a new project in Runner's own folder. */
    post("/setup/project") {
        val (name, text) = call.receive<NewProject>()
        val slug = name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "project" }
        val parent = app.home.resolve("projects")
        val folder = generateSequence(1) { it + 1 }.map { parent.resolve(if (it == 1) slug else "$slug-$it") }.first { !it.exists() }.createDirectories()
        try {
            call.respond(HttpStatusCode.Created, create(app, folder.resolve("runner.yaml"), text))
        } catch (e: Exception) { delete(folder); throw e }
    }
    get("/projects/{id}/check") {
        val project = project(app)
        call.respond(app.doctor.check(read(project).valid(), Path.of(project.configPath).parent))
    }
    post("/mobile/install") { app.appium.install(); call.respond(HttpStatusCode.NoContent) }
    get("/mobile/devices") { call.respond(app.devices.list()) }
    get("/projects/{id}/targets") {
        val config = read(project(app)).valid()
        val folder = config.folders[call.request.queryParameters["tests"]] ?: throw NotFound("Folder")
        call.respond(when {
            folder.framework == "appium" -> Targets("device", app.devices.list())
            folder.targets.isNotEmpty() -> Targets("name", folder.targets.map { named(it) })
            folder.framework == "playwright" -> {
                val repo = config.repos.getValue(folder.repo)
                val sha = app.git.resolve(repo.url, call.request.queryParameters["branch"] ?: repo.branch)
                val path = folder.path.trim('/').let { if (it.isEmpty()) "" else "$it/" }
                val file = app.git.files(repo.url, sha, folder.path).firstOrNull { Regex("""playwright\.config\.[cm]?[jt]s""").matches(it.removePrefix(path)) }
                Targets("project", file?.let { playwrightProjects(app.git.text(repo.url, sha, it)) }.orEmpty().map { named(it) })
            }
            else -> Targets("name", emptyList())
        })
    }
}

/** The port of `8080:80` in a Compose file. Ports of databases and brokers say nothing about where the application answers. */
fun publishedPort(compose: String): Int? = Regex("""(?m)^\s*-\s*["']?(?:[\d.]+:)?(\d{2,5}):(\d{2,5})(?:/tcp)?["']?\s*(?:#.*)?$""").findAll(compose)
    .firstOrNull { it.groupValues[2] !in setOf("5432", "3306", "6379", "27017", "9092", "5672", "15672", "9200", "1433") }?.groupValues?.get(1)?.toInt()

private fun named(name: String) = Device(name, name, "", "name", true)

/** Names of the projects in a Playwright configuration, such as `Mobile Chrome`. Only those that are written out. */
fun playwrightProjects(text: String): List<String> {
    val code = Code(text)
    val open = Regex("""\bprojects\s*:\s*(\[)""").find(code.bare)?.groups?.get(1)?.range?.first ?: return emptyList()
    return code.parts(open).mapNotNull { part -> code.firstNonBlank(part)?.takeIf { code.bare[it] == '{' }?.let { code.fields(it)["name"] }?.let { code.stringAt(it.first) } }
}
