package dev.runner.tests

import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readLines
import kotlin.io.path.writeText

/** What Runner's own reporter wrote while Playwright was running, for a run that ended before the report. */
object LiveResults {
    @Serializable private data class Line(val id: String, val project: String? = null, val name: String, val status: TestStatus, val seconds: Double, val error: String = "", val attachments: List<String> = emptyList())
    private val JSON = Json { ignoreUnknownKeys = true }

    fun reporter(reportDir: Path): Path = reportDir.resolve("runner-reporter.cjs")
    fun file(reportDir: Path): Path = reportDir.resolve("results.jsonl")
    fun install(reportDir: Path) = reporter(reportDir).writeText(LiveResults::class.java.getResource("/playwright-reporter.cjs")!!.readText())

    fun read(reportDir: Path, withProject: Boolean): List<TestResult> {
        val file = file(reportDir)
        if (!file.exists()) return emptyList()
        // The last line may be half written. A retry replaces the first try.
        val tests = file.readLines().mapNotNull { try { JSON.decodeFromString<Line>(it) } catch (_: SerializationException) { null } }.associateBy { it.id }.values
        return JUnitReport.named(tests.map { line ->
            val text = line.error.ifBlank { null }
            line.project to TestResult(line.name, line.status, line.seconds, JUnitReport.causeOf(text.orEmpty()).takeIf { line.status == TestStatus.FAILED }, text, line.attachments)
        }, withProject)
    }
}

/** Finds the line of a command's output that says why it failed. */
class ErrorLine {
    private var after = false
    private var clear: String? = null
    private var vague: String? = null
    @Synchronized fun read(line: String) {
        val text = line.trim()
        when {
            after && text.isNotEmpty() -> { clear = clear ?: text; after = false }
            text.startsWith("* What went wrong") -> after = true
            clear == null && CLEAR.containsMatchIn(text) -> clear = text
            text.startsWith("npm error") || text.startsWith("npm ERR!") -> if (!Regex("""(?i)complete log|\.log$|code |errno|^npm err\S*$""").containsMatchIn(text)) vague = vague ?: text
        }
    }
    val text: String? get() = (clear ?: vague)?.take(300)
    private companion object { val CLEAR = Regex("""^(?:\[?ERROR]?:? |[Ee]rror: |[\w.]*(?:Error|Exception): |e: |fatal: |Cannot connect to |\S+: (?:command )?not found$|.*: command not found$|.*\berror TS\d+: )""") }
}
