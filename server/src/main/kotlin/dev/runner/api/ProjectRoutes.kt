package dev.runner.api

import dev.runner.App
import dev.runner.config.ConfigFile
import dev.runner.config.ConfigParser
import dev.runner.config.InvalidConfig
import dev.runner.config.ConfigText
import dev.runner.config.FolderUse
import dev.runner.config.ParseResult
import dev.runner.config.ProjectConfig
import dev.runner.config.commands
import dev.runner.config.commandsHash
import dev.runner.coverage.Coverage
import dev.runner.coverage.CoverageScanner
import dev.runner.coverage.ListException
import dev.runner.coverage.Rules
import dev.runner.coverage.TestList
import dev.runner.run.CommandsNotApproved
import dev.runner.run.InvalidRequest
import dev.runner.run.NotFound
import dev.runner.run.RunStatus
import dev.runner.run.isBelow
import dev.runner.run.startsApplication
import dev.runner.scan.FolderScanner
import dev.runner.store.Project
import dev.runner.store.delete
import dev.runner.tests.TestStatus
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
import java.time.Instant
import java.util.UUID
import kotlin.io.path.isDirectory
import kotlin.io.path.name

fun Route.projectRoutes(app: App) {
    get("/projects") { call.respond(app.projects.list()) }
    post("/projects") { call.respond(add(app, call.receive<AddProject>().configPath)) }

    post("/projects/{id}/remove") {
        val project = project(app)
        if (app.runs.withStatus(RunStatus.QUEUED, RunStatus.RUNNING).any { it.projectId == project.id }) throw InvalidRequest("A run of this project is going or waiting. Stop it first.")
        app.projects.remove(project.id)
        call.respond(HttpStatusCode.NoContent)
    }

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
    get("/projects/{id}/flaky") { 
        val project = project(app)
        val config = (read(project).parsed as? ParseResult.Ok)?.config
        call.respond(app.runs.flaky(project.id) { config == null || config.startsApplication(it) })
    }
    get("/projects/{id}/tests") { call.respond(tests(app, project(app), call.request.queryParameters["tests"])) }

    get("/projects/{id}/presets") {
        call.respond(read(project(app)).valid().presets.map { p ->
            PresetMessage(p.name, p.tests, p.environment, p.branches, p.target, p.schedule?.toString(), p.days.sorted().map { it.name.take(3).lowercase() }, app.scheduler.next(p)?.toString())
        })
    }
    post("/projects/{id}/presets/start") {
        val project = project(app)
        val (name, confirmed) = call.receive<StartPreset>()
        val preset = read(project).valid().presets.firstOrNull { it.name == name } ?: throw NotFound("Saved run")
        val run = app.queue.submitPreset(project.id, preset, confirmed)
        call.respond(HttpStatusCode.Created, run.toMessage(null))
    }

    get("/projects/{id}/coverage") { call.respond(coverage(app, project(app))) }
    post("/projects/{id}/coverage/scan") {
        val project = project(app)
        app.projects.saveCoverage(project.id, JSON.encodeToString(scan(app, project, read(project).valid(), call.receive<ScanCoverage>().branches)))
        call.respond(coverage(app, project))
    }
}

/** What the last runs say about each test, and tests that a coverage scan found but no run has had yet. */
private fun tests(app: App, project: Project, folder: String?): TestsMessage {
    val history = app.runs.history(project.id, folder, runs = 12)
    val byRun = history.map { (_, outcomes) -> outcomes.associateBy { it.name } }
    val found = app.projects.coverage(project.id)?.let { JSON.decodeFromString<Coverage>(it).tests }.orEmpty()
    return TestsMessage(
        history.map { (run, _) -> HistoryRun(run.id, run.status, run.createdAt.toString(), run.refs.firstOrNull { it.folder == run.testsFolder }?.branch) },
        (byRun.flatMap { it.keys } + found).distinct().sorted().map { name ->
            val outcomes = byRun.map { it[name] }
            val ran = outcomes.filterNotNull().filter { it.status != TestStatus.SKIPPED }
            TestHistory(
                name, outcomes.map { o -> o?.let { HistoryOutcome(it.status, it.label, it.seconds) } }, ran.takeIf { it.isNotEmpty() }?.let { all -> all.count { it.status == TestStatus.PASSED }.toDouble() / all.size },
                ran.takeIf { it.isNotEmpty() }?.let { all -> all.sumOf { it.seconds } / all.size }, ran.firstOrNull { it.status == TestStatus.FAILED }?.cause,
            )
        },
    )
}

private fun coverage(app: App, project: Project): CoverageMessage {
    val links = (read(project).parsed as? ParseResult.Ok)?.config?.coverageLinks.orEmpty()
    val coverage = app.projects.coverage(project.id)?.let { JSON.decodeFromString<Coverage>(it).with(links) }
    val last = mutableMapOf<String, TestStatus>()
    app.runs.history(project.id, null, runs = 12).forEach { (_, outcomes) -> outcomes.forEach { last.putIfAbsent(it.name.replace(Regex("^\\[[^]]*] › "), ""), it.status) } }
    return CoverageMessage(coverage, coverage?.unlinked.orEmpty(), last)
}

/** Reads the code of the application and test folders on [branches], or on the default ones. */
private suspend fun scan(app: App, project: Project, config: ProjectConfig, branches: Map<String, String>): Coverage {
    val tests = config.folders.filter { it.value.use == FolderUse.TESTS }.ifEmpty { throw InvalidRequest("No folder is used as tests yet.") }
    val apps = config.folders.filter { it.value.use == FolderUse.APP }.ifEmpty { throw InvalidRequest("No folder is used as an application yet.") }
    val work = app.home.resolve("work/scan-${UUID.randomUUID()}")
    return withContext(Dispatchers.IO) {
        try {
            val copies = mutableMapOf<Pair<String, String>, Pair<Path, String>>()
            val folders = (apps + tests).mapValues { (key, folder) ->
                val repo = config.repos.getValue(folder.repo); val branch = branches[key] ?: repo.branch
                val (copy, sha) = copies.getOrPut(repo.url to branch) {
                    app.git.fetch(repo.url)
                    val sha = app.git.resolve(repo.url, branch); val copy = work.resolve(copies.size.toString())
                    app.git.checkout(repo.url, sha, copy)
                    copy to sha
                }
                val path = copy.resolve(folder.path.trim('/')).normalize()
                if (!path.isDirectory() || !isBelow(path, copy)) throw InvalidRequest("Folder ${folder.path} does not exist on branch $branch.")
                Triple(path, "$branch at ${sha.take(10)}", copy)
            }
            val how = config.coverage
            val rules = if (how.rules.isEmpty()) emptyList() else folders.values.map { it.third }.distinct().flatMap { Rules.read(it, how.rules, Regex(how.ruleId)) }.distinctBy { it.id }
            val pages = apps.map { (key, folder) -> CoverageScanner.App(key, folders.getValue(key).first, folder.pages, folder.testId ?: "data-testid") }
            tests.map { (key, folder) ->
                val (dir, _, copy) = folders.getValue(key)
                var note: String? = null
                val listed = if (how.tests == "code" || how.tests == null && folder.framework != "playwright") null else try {
                    // Listing loads the project's code, as a run does.
                    if (app.projects.approvedCommands(project.id) != config.commandsHash()) throw ListException("the commands of runner.yaml are not approved yet. Start a run once")
                    TestList(app.processes).of(folder, dir, copy, (config.env + folder.env).filterValues { "\${" !in it })
                } catch (e: ListException) { note = "The tests of $key were read from the code, because ${e.message}."; null }
                CoverageScanner.scan(pages, CoverageScanner.Tests(dir, folder.pageObjects, listed), Instant.now().toString(), folders.mapValues { it.value.second }, how, rules).let { found -> note?.let { found.copy(problems = found.problems + it) } ?: found }
            }.reduce(Coverage::plus)
        } finally {
            delete(work)
        }
    }
}

internal fun RoutingContext.project(app: App): Project =
    call.parameters["id"]?.toLongOrNull()?.let(app.projects::get) ?: throw NotFound("Project")

private fun RoutingContext.repoUrl(app: App): String =
    read(project(app)).valid().repos[call.parameters["repo"]]?.url ?: throw NotFound("Repository")

internal fun read(project: Project): ConfigText = try {
    ConfigFile(Path.of(project.configPath)).read()
} catch (_: IOException) {
    throw NotFound("The file ${project.configPath} was")
}

private fun rename(app: App, project: Project, text: ConfigText) {
    val name = (text.parsed as? ParseResult.Ok)?.config?.project ?: return
    if (name != project.name) app.projects.rename(project.id, name)
}

/** Adds a project with a file that does not exist yet. */
internal fun create(app: App, path: Path, text: String): Project {
    val file = ConfigFile(path)
    val config = ConfigParser.parse(text).let { it as? ParseResult.Ok ?: throw InvalidConfig((it as ParseResult.Invalid).errors) }.config
    file.createIfMissing(text)
    return app.projects.add(path, config.project)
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
