package dev.runner.coverage

import dev.runner.config.FolderConfig
import dev.runner.process.CommandSpec
import dev.runner.process.ProcessRunner
import dev.runner.process.SecretMask
import dev.runner.process.awaitOrStop
import dev.runner.tests.ErrorLine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/** A test as the framework itself names it. [tags] start with `@`. [line] is where its call begins, in [file] below the folder with the tests. */
data class ListedTest(val name: String, val tags: Set<String>, val file: String, val line: Int)

class ListException(message: String) : Exception(message)

/**
 * Asks Playwright for its tests. Neither the application nor a browser is started, but the configuration and the test files are loaded,
 * so this needs the packages and the same trust as a run.
 */
class TestList(private val processes: ProcessRunner) {
    @Serializable private data class Report(val suites: List<Suite> = emptyList(), val errors: List<Failure> = emptyList())
    @Serializable private data class Suite(val title: String = "", val specs: List<Spec> = emptyList(), val suites: List<Suite> = emptyList())
    @Serializable private data class Spec(val title: String, val tags: List<String> = emptyList(), val file: String = "", val line: Int = 0)
    @Serializable private data class Failure(val message: String? = null)

    /** [root] is the copy of the repository around [dir]. */
    suspend fun of(folder: FolderConfig, dir: Path, root: Path, env: Map<String, String>): List<ListedTest> {
        if (folder.framework != "playwright") throw ListException("only Playwright can list its tests")
        packages(dir, root)?.let { (command, at) -> run(command, at, env, 5.minutes) }
        val config = Regex("""\s(?:-c|--config)[=\s]+(\S+)""").find(folder.run.orEmpty())?.groupValues?.get(1)?.let { " --config=$it" }.orEmpty()
        return parse(run("npx --no-install playwright test$config --list --reporter=json", dir, env, 2.minutes))
    }

    /** Installs what the lock file says, unless it is there. Scripts of packages are not needed to read tests, so they do not run. */
    private fun packages(dir: Path, root: Path): Pair<String, Path>? {
        val above = generateSequence(dir) { if (it == root) null else it.parent }.toList()
        if (above.any { it.resolve("node_modules").isDirectory() }) return null
        for (at in above) for ((lock, command) in LOCKS) if (at.resolve(lock).exists()) return command to at
        val at = above.firstOrNull { it.resolve("package.json").exists() } ?: throw ListException("there is no package.json")
        return "npm install --ignore-scripts --no-package-lock --no-audit --no-fund" to at
    }

    private suspend fun run(command: String, dir: Path, env: Map<String, String>, limit: Duration): String {
        val lines = CopyOnWriteArrayList<String>(); val error = ErrorLine()
        val code = try {
            withTimeoutOrNull(limit) { processes.start(CommandSpec(command, dir, mapOf("CI" to "1") + env), SecretMask(emptyList())) { lines += it; error.read(it) }.awaitOrStop() }
        } catch (e: IOException) { throw ListException("$command could not start: ${e.message}") }
        val text = lines.joinToString("\n")
        // With errors in a file Playwright still writes its list, and says there what is wrong.
        if (code != 0 && "\"suites\"" !in text) throw ListException(if (code == null) "\"$command\" took longer than $limit" else "\"$command\" ended with code $code${error.text?.let { ": $it" }.orEmpty()}")
        return text
    }

    companion object {
        private val JSON = Json { ignoreUnknownKeys = true }
        private val LOCKS = listOf(
            "package-lock.json" to "npm ci --ignore-scripts --prefer-offline --no-audit --no-fund", "pnpm-lock.yaml" to "pnpm install --frozen-lockfile --ignore-scripts --prefer-offline",
            "yarn.lock" to "yarn install --frozen-lockfile --ignore-scripts",
        )

        /** Something else may be printed around the JSON, for example by the configuration. */
        fun parse(text: String): List<ListedTest> {
            val start = Regex("""(?m)^\{\s*$""").find(text)?.range?.first ?: text.indexOf('{')
            val report = try { JSON.decodeFromString<Report>(text.substring(start.coerceAtLeast(0), text.lastIndexOf('}') + 1)) } catch (_: SerializationException) { throw ListException("Playwright's list could not be read") }
            fun walk(suite: Suite, above: List<String>): List<ListedTest> {
                val titles = above + suite.title
                return suite.specs.map { ListedTest((titles + it.title).filter(String::isNotEmpty).joinToString(" › "), it.tags.mapTo(linkedSetOf()) { tag -> "@" + tag.removePrefix("@") }, it.file, it.line) } + suite.suites.flatMap { walk(it, titles) }
            }
            // A test is listed once for every project.
            val tests = report.suites.flatMap { walk(it, emptyList()) }.distinctBy { it.name }
            if (tests.isEmpty() && report.errors.isNotEmpty()) throw ListException(report.errors.first().message.orEmpty().lineSequence().firstOrNull { it.isNotBlank() }?.trim() ?: "Playwright could not load the tests")
            return tests
        }
    }
}
