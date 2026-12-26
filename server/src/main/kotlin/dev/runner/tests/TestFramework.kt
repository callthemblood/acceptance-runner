package dev.runner.tests

import dev.runner.config.FolderConfig
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.nio.file.Path

@Serializable
sealed interface Selection {
    @Serializable @SerialName("all") data object All : Selection
    @Serializable @SerialName("names") data class Names(val names: List<String>, val times: Int = 1) : Selection
}

/** [resultsGlob] is relative to the folder, or absolute. The project's own settings win over [defaults], and [env] wins over them. */
data class TestCommand(val command: String, val env: Map<String, String>, val resultsGlob: String, val defaults: Map<String, String> = emptyMap())

/** Knows how to choose tests and where a framework leaves its JUnit XML. */
interface TestFramework {
    /** [target]: what to test on, where the framework itself can choose it. */
    fun command(folder: FolderConfig, selection: Selection, reportDir: Path, target: String? = null, maxFailures: Int? = null): TestCommand
}

fun frameworkOf(id: String): TestFramework = when (id) {
    // Appium tests are written with the same tools and leave the same reports.
    "selenium", "appium" -> Selenium
    "playwright" -> Playwright
    else -> error("Unknown framework $id")
}

/** `[Pixel 7] › a.spec.ts › pays` without its Playwright project. */
fun String.withoutProject() = replace(Regex("""^\[[^]]*] › """), "")

/** The report numbers equal names: `A.x #2`. */
fun String.withoutNumber() = replace(Regex(" #\\d+$"), "")

private fun quoted(text: String) = "'" + text.replace("'", "'\\''") + "'"

/** Commands of Maven, whose reports are in another place than those of Gradle. */
val MAVEN = Regex("(^|[\\s/])mvnw?(\\s|$)")

private object Selenium : TestFramework {
    /** An option in front, then the word with the filter: `--tests {filter}` or `-Dtest={filter}`. */
    private val FILTER = Regex("""(?:(-\S+)\s+)?(\S*)\{filter}(\S*)""")

    override fun command(folder: FolderConfig, selection: Selection, reportDir: Path, target: String?, maxFailures: Int?): TestCommand {
        val run = folder.run.orEmpty()
        val command = when (selection) {
            Selection.All -> FILTER.replace(run) { if (it.isAlone()) "" else it.groupValues[1] }.replace(Regex(" {2,}"), " ").trim()
            is Selection.Names -> {
                if ("{filter}" !in run) throw ReportException("The test command has no {filter}, so Runner cannot run only some of the tests.")
                FILTER.replace(run) { filter(it, selection.names) }
            }
        }
        return TestCommand(command, emptyMap(), folder.results ?: if (MAVEN.containsMatchIn(run)) "target/surefire-reports/*.xml" else "build/test-results/**/*.xml")
    }

    private fun MatchResult.isAlone() = groupValues[2].trim('"', '\'').isEmpty() && groupValues[3].trim('"', '\'').isEmpty()

    private fun filter(match: MatchResult, names: List<String>): String {
        val option = match.groupValues[1]
        // The names are quoted here. Quotes from the file would make the shell read them differently.
        val (before, after) = match.groupValues.drop(2).map { it.replace(Regex("[\"']"), "") }
        val patterns = names.map(::pattern).distinct()
        if (match.isAlone()) return patterns.joinToString(" ") { listOf(option, quoted(it)).filter(String::isNotEmpty).joinToString(" ") }
        // Maven separates the method with a hash.
        val list = if (before.startsWith("-Dtest=") || before.startsWith("-Dit.test=")) patterns.map { it.substringBeforeLast('.') + "#" + it.substringAfterLast('.') } else patterns
        return listOf(option, before + quoted(list.joinToString(",")) + after).filter(String::isNotEmpty).joinToString(" ")
    }

    /** Reports show parameters after the method's name, and build tools do not find a test by them. */
    private fun pattern(repeated: String): String {
        val name = repeated.withoutNumber()
        val parameters = Regex("""(\.\[|\s*\(|\[).*$""").find(name) ?: return name
        return name.take(parameters.range.first) + if (parameters.value.startsWith(".")) ".*" else "*"
    }
}

private object Playwright : TestFramework {
    private const val SEPARATOR = " › "
    private val PROJECT = Regex("""^\[[^]]*]$""")

    /** With CI set, the usual configuration starts its own web server and never tests one that already runs on the port. */
    override fun command(folder: FolderConfig, selection: Selection, reportDir: Path, target: String?, maxFailures: Int?): TestCommand {
        val run = folder.run.orEmpty()
        val report = reportDir.resolve("junit.xml").toString()
        val command = buildString {
            append(run)
            if (Regex("""^npm\s""").containsMatchIn(run) && !Regex("""\s--(\s|$)""").containsMatchIn(run)) append(" --")
            append(" --reporter=list,junit,").append(quoted(LiveResults.reporter(reportDir).toString()))
            if (maxFailures != null) append(" --max-failures=$maxFailures")
            if (folder.traceAlways) append(" --trace=on")
            if (target != null) append(" --project=").append(quoted(target))
            if (selection is Selection.Names && selection.times > 1) append(" --repeat-each=${selection.times} --retries=0")
            if (selection is Selection.Names) append(" --grep ").append(quoted("(^| )(" + selection.names.map(::pattern).distinct().joinToString("|") + ")(?= @|$)"))
        }
        return TestCommand(command, mapOf("PLAYWRIGHT_JUNIT_OUTPUT_FILE" to report, "RUNNER_RESULTS_FILE" to LiveResults.file(reportDir).toString()), report, defaults = mapOf("CI" to "1"))
    }

    /** Playwright matches project, file and titles joined with spaces. All of them are given, so that `adds` does not find `adds twice`. */
    private fun pattern(name: String): String {
        val parts = name.withoutNumber().split(SEPARATOR).let { if (PROJECT.matches(it.first())) listOf(it.first().removeSurrounding("[", "]")) + it.drop(1) else it }
        return parts.joinToString(" ").replace(Regex("""[\\^$.*+?()\[\]{}|/]""")) { "\\" + it.value }
    }
}
