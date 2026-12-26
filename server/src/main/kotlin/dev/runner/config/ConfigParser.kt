package dev.runner.config

import com.charleskorn.kaml.EmptyYamlDocumentException
import com.charleskorn.kaml.Yaml
import com.charleskorn.kaml.YamlException
import com.charleskorn.kaml.YamlList
import com.charleskorn.kaml.YamlMap
import com.charleskorn.kaml.YamlNode
import com.charleskorn.kaml.YamlNull
import com.charleskorn.kaml.YamlScalar
import java.time.DayOfWeek
import java.time.LocalTime
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

val FRAMEWORKS = listOf("selenium", "playwright", "appium")

object ConfigParser {
    fun parse(text: String): ParseResult {
        val root = try {
            Yaml.default.parseToYamlNode(text)
        } catch (_: EmptyYamlDocumentException) {
            return ParseResult.Invalid(listOf(ConfigError(null, "", "The file is empty.")))
        } catch (e: YamlException) {
            return ParseResult.Invalid(listOf(ConfigError(e.line, "", e.message)))
        }
        if (root !is YamlMap) return ParseResult.Invalid(listOf(ConfigError(root.location.line, "", "The file must start with project, repos and folders.")))
        val errors = mutableListOf<ConfigError>()
        val config = Section(root, "", errors).project()
        return if (errors.isEmpty()) ParseResult.Ok(config) else ParseResult.Invalid(errors)
    }
}

private val NAME = Regex("[A-Za-z0-9_-][A-Za-z0-9._-]*")
private val VARIABLE = Regex("[A-Za-z_][A-Za-z0-9_]*")

private fun Section.project(): ProjectConfig {
    val project = required("project")
    val repos = sections("repos") { RepoConfig(repoUrl(), branch()) }
    val folders = sections("folders") { folder(repos.keys) }
    val environments = sections("environments") { environment(folders.keys) }
    val known = items("known_failures") { KnownFailure(required("test"), text("cause"), text("note")) }
    val flaky = items("flaky_tests") { FlakyMark(required("test"), text("note")) }
    val presets = items("presets") { preset(folders, environments) }
    presets.groupBy { it.name }.filter { it.key.isNotEmpty() && it.value.size > 1 }.keys.forEach { error("presets", "Two saved runs are named \"$it\".") }
    val links = items("coverage_links") { CoverageLink(required("test"), required("page")) }
    val env = variables("env")
    val coverage = nested("coverage") { coverage() } ?: CoverageConfig()
    ignore("release")
    reportUnknown()
    return ProjectConfig(project, repos, folders, environments, known, flaky, presets, links, env, coverage)
}

private fun Section.coverage(): CoverageConfig {
    val tests = text("tests")
    if (tests != null && tests !in setOf("list", "code")) error("tests", "Tests must be list or code.")
    val tag = text("tag") ?: CoverageConfig().tag
    if ("{page}" !in tag || !tag.startsWith("@")) error("tag", "A tag starts with @ and has {page} in it, for example \"@{page}\".")
    val id = text("rule_id") ?: CoverageConfig().ruleId
    if (runCatching { Regex(id) }.isFailure) error("rule_id", "This is not a regular expression.")
    return CoverageConfig(tests, listOrText("exclude"), tag, text("elements") == null || flag("elements"), listOrText("rules"), id)
}

private fun Section.repoUrl(): String = required("url").also {
    if (it.startsWith("-") || it.any { c -> c.isISOControl() || (c.isWhitespace() && !(c == ' ' && it.startsWith("/"))) }) error("url", "Repository address is not valid.")
}

private fun Section.branch(): String = required("branch").also {
    if (it.startsWith("-")) error("branch", "Branch name is not valid.")
}

private fun Section.folder(repos: Set<String>): FolderConfig {
    val repo = required("repo")
    if (repo.isNotEmpty() && repo !in repos) error("repo", "Repository \"$repo\" is not defined in repos.")
    val path = inside("path") ?: "/"
    val use = when (val value = required("use")) {
        "app" -> FolderUse.APP
        "tests" -> FolderUse.TESTS
        else -> FolderUse.APP.also { if (value.isNotEmpty()) error("use", "Use must be app or tests.") }
    }
    val start = when (text("start")) {
        null, "environment" -> StartMode.ENVIRONMENT
        "by-tests" -> StartMode.BY_TESTS
        else -> StartMode.ENVIRONMENT.also { error("start", "Start must be environment or by-tests.") }
    }
    val tests = use == FolderUse.TESTS
    val framework = if (tests) required("framework") else text("framework")
    if (!framework.isNullOrEmpty() && framework !in FRAMEWORKS) error("framework", "Framework must be one of: ${FRAMEWORKS.joinToString()}.")
    return FolderConfig(
        repo = repo, path = path, use = use, build = commands("build"), start = start, pages = text("pages"),
        framework = framework, install = commands("install"), run = if (tests) required("run") else text("run"),
        results = inside("results"), artifacts = inside("artifacts"), pageObjects = inside("page_objects"),
        testId = text("test_id"), targets = texts("targets"), traceAlways = always("trace"),
        before = commands("before"), after = commands("after"), timeout = duration("timeout"), maxFailures = count("max_failures"), env = variables("env"),
        envFile = text("env_file"), secrets = secrets(),
    )
}

private fun Section.environment(folders: Set<String>, service: Boolean = false): EnvironmentConfig {
    val folder = text("folder")
    if (folder != null && folder !in folders) error("folder", "Folder \"$folder\" is not defined in folders.")
    val start = commands("start")
    val url = if (service) null else address("url")
    if (service && start == null) error("start", "\"start\" is required.")
    val services = if (service) emptyMap() else sections("services") { environment(folders, service = true) }
    if (!service && start == null && url == null && services.isEmpty()) errorHere("An environment needs a start command or a url.")
    val status = text("ready_status")?.let { value -> value.toIntOrNull()?.takeIf { it in 100..599 } ?: null.also { error("ready_status", "The status must be a number such as 401.") } }
    return EnvironmentConfig(
        folder = folder, start = start, stop = commands("stop"), ready = ready(), readyStatus = status, readyText = text("ready_text"), timeout = duration("timeout") ?: 10.minutes,
        url = url, confirm = !service && flag("confirm"), env = variables("env"), services = services, envFile = text("env_file"), secrets = secrets(),
    )
}

private fun Section.preset(folders: Map<String, FolderConfig>, environments: Map<String, EnvironmentConfig>): Preset {
    val name = required("name")
    val tests = required("tests")
    if (tests.isNotEmpty() && folders[tests]?.use != FolderUse.TESTS) error("tests", "Folder \"$tests\" is not used as tests.")
    val environment = text("environment")
    if (environment != null && environment !in environments) error("environment", "Environment \"$environment\" is not defined in environments.")
    val branches = pairs("branches").filterValues { it.isNotEmpty() }
    val target = text("target")
    branches.keys.firstOrNull { it !in folders }?.let { error("branches", "Folder \"$it\" is not defined in folders.") }
    val schedule = text("schedule")?.let { value ->
        Regex("""([01]?\d|2[0-3]):([0-5]\d)""").matchEntire(value)?.destructured?.let { (hour, minute) -> LocalTime.of(hour.toInt(), minute.toInt()) }
            ?: null.also { error("schedule", "Schedule must be a time such as 02:00.") }
    }
    if (schedule != null && environments[environment]?.confirm == true) error("schedule", "Runs against $environment need a confirmation, so they cannot start by themselves.")
    val days = texts("days").mapNotNull { day ->
        DayOfWeek.entries.firstOrNull { it.name.take(3).equals(day, ignoreCase = true) } ?: null.also { error("days", "Days are mon, tue, wed, thu, fri, sat and sun.") }
    }
    return Preset(name, tests, environment, branches, schedule, if (days.isEmpty()) DayOfWeek.entries.toSet() else days.toSet(), target, count("max_failures"))
}

private fun Section.address(field: String): String? = text(field)?.also {
    if (!it.startsWith("http://") && !it.startsWith("https://") || runCatching { java.net.URI(it).host }.getOrNull() == null) {
        error(field, "Address must start with http:// or https://.")
    }
}

/** One address, several separated by commas, or a list. */
private fun Section.ready(): List<String> = listOrText("ready").flatMap { it.split(',') }.map { it.trim() }.filter { it.isNotEmpty() }.onEach { address ->
    val uri = runCatching { java.net.URI(address) }.getOrNull()
    if (uri?.host == null || uri.scheme !in setOf("http", "https", "tcp") || uri.scheme == "tcp" && uri.port < 0) error("ready", "Address must start with http:// or https://, or be tcp://host:port.")
}

private fun Section.duration(field: String): Duration? = text(field)?.let { value ->
    Duration.parseOrNull(value)?.takeIf { it.isPositive() && it.isFinite() } ?: null.also { error(field, "Timeout must be a time such as 90s or 10m.") }
}

private fun Section.count(field: String): Int? = text(field)?.let { value -> value.toIntOrNull()?.takeIf { it > 0 } ?: null.also { error(field, "\"$field\" must be a number such as 5.") } }

/** One command, or a list of them that ends at the first one that fails. */
private fun Section.commands(field: String): String? = listOrText(field).map { it.trim() }.filter { it.isNotEmpty() }.let { all ->
    all.singleOrNull() ?: all.joinToString(" && ") { if (Regex("[|;&\n]").containsMatchIn(it)) "{ $it\n}" else it }.ifEmpty { null }
}

private fun Section.variables(field: String): Map<String, String> = pairs(field).onEach { (name, _) ->
    if (!VARIABLE.matches(name)) error(field, "\"$name\" is not a name of a variable.")
    else if (name.startsWith("RUNNER_") || name == "COMPOSE_PROJECT_NAME") error(field, "Runner sets $name itself.")
}

private fun Section.secrets(): List<String> = texts("secrets").onEach {
    if (!VARIABLE.matches(it)) error("secrets", "List the names of variables here, not their values.")
}

/** A path or a pattern below the folder. A leading slash means the folder itself. */
private fun Section.inside(field: String): String? = text(field)?.let { value ->
    if (value.split('/', '\\').any { it == ".." }) error(field, "Path must stay inside the repository.")
    value.trim('/').removePrefix("./").ifEmpty { "/" }
}

/** One map of the file. Remembers which fields were read, so that a mistyped name is an error. */
private class Section(private val node: YamlMap, private val name: String, private val errors: MutableList<ConfigError>, private val keyLine: Int = node.location.line) {
    private val known = mutableSetOf<String>()

    private fun path(field: String) = if (name.isEmpty()) field else "$name.$field"
    private fun entry(field: String) = node.entries.entries.firstOrNull { it.key.content == field }
    private fun value(field: String): YamlNode? {
        known += field
        return entry(field)?.value?.takeIf { it !is YamlNull }
    }

    fun error(field: String, message: String) {
        errors += ConfigError(entry(field)?.key?.location?.line ?: keyLine, path(field), message)
    }
    fun errorHere(message: String) { errors += ConfigError(keyLine, name, message) }
    fun ignore(field: String) { known += field }

    fun text(field: String): String? = when (val value = value(field)) {
        null -> null
        is YamlScalar -> value.content.trim().ifEmpty { null }
        else -> null.also { error(field, "\"$field\" must be text.") }
    }

    fun required(field: String): String {
        val before = errors.size
        val value = text(field)
        if (value == null && errors.size == before) error(field, "\"$field\" is required.")
        return value.orEmpty()
    }

    fun flag(field: String): Boolean = when (text(field)) {
        null, "false" -> false
        "true" -> true
        else -> false.also { error(field, "\"$field\" must be true or false.") }
    }

    fun always(field: String): Boolean = when (text(field)) {
        null, "failures" -> false
        "on" -> true
        else -> false.also { error(field, "\"$field\" must be on or failures.") }
    }

    fun pairs(field: String): Map<String, String> = when (val value = value(field)) {
        null -> emptyMap()
        is YamlMap -> value.entries.entries.mapNotNull { (key, item) ->
            when (item) {
                is YamlScalar -> key.content to item.content
                is YamlNull -> key.content to ""
                else -> null.also { error(field, "\"${key.content}\" must be text.") }
            }
        }.toMap()
        else -> emptyMap<String, String>().also { error(field, "\"$field\" must be a list of names with values.") }
    }

    fun listOrText(field: String): List<String> = if (entry(field)?.value is YamlList) texts(field) else listOfNotNull(text(field))

    fun texts(field: String): List<String> = when (val value = value(field)) {
        null -> emptyList()
        is YamlList -> value.items.mapNotNull { (it as? YamlScalar)?.content }.also { if (it.size != value.items.size) error(field, "\"$field\" must be a list of names.") }
        else -> emptyList<String>().also { error(field, "\"$field\" must be a list.") }
    }

    fun <T> sections(field: String, read: Section.() -> T): Map<String, T> {
        val map = when (val value = value(field)) {
            null -> return emptyMap()
            is YamlMap -> value
            else -> return emptyMap<String, T>().also { error(field, "\"$field\" must be a list of names with settings.") }
        }
        return map.entries.entries.mapNotNull { (key, value) ->
            val at = "${path(field)}.${key.content}"
            // Names become folders on disk and parts of variable names.
            if (!NAME.matches(key.content)) { errors += ConfigError(key.location.line, at, "Use letters, digits, dots, - and _ in names."); return@mapNotNull null }
            if (value !is YamlMap) { errors += ConfigError(key.location.line, at, "\"${key.content}\" needs settings."); return@mapNotNull null }
            val section = Section(value, at, errors, key.location.line)
            key.content to section.read().also { section.reportUnknown() }
        }.toMap()
    }

    fun <T> nested(field: String, read: Section.() -> T): T? = when (val value = value(field)) {
        null -> null
        is YamlMap -> Section(value, path(field), errors, entry(field)!!.key.location.line).let { section -> section.read().also { section.reportUnknown() } }
        else -> null.also { error(field, "\"$field\" needs settings.") }
    }

    fun <T> items(field: String, read: Section.() -> T): List<T> {
        val list = when (val value = value(field)) {
            null -> return emptyList()
            is YamlList -> value
            else -> return emptyList<T>().also { error(field, "\"$field\" must be a list.") }
        }
        return list.items.mapIndexedNotNull { i, item ->
            val at = "${path(field)}.$i"
            if (item !is YamlMap) { errors += ConfigError(item.location.line, at, "Item ${i + 1} needs settings."); return@mapIndexedNotNull null }
            val section = Section(item, at, errors)
            section.read().also { section.reportUnknown() }
        }
    }

    fun reportUnknown() {
        for (key in node.entries.keys) if (key.content !in known) {
            errors += ConfigError(key.location.line, path(key.content), "Unknown field \"${key.content}\".")
        }
    }
}
