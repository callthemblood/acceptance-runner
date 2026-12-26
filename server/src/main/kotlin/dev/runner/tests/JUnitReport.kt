package dev.runner.tests

import dev.runner.evidence.StepText
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler
import java.io.IOException
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.io.path.inputStream
import kotlin.io.path.name

enum class TestStatus { PASSED, FAILED, SKIPPED }

/** [name] is `Class.method` or `file › title`. [attachments] are absolute paths as the report gives them: check them before use. */
data class TestResult(
    val name: String,
    val status: TestStatus,
    val seconds: Double,
    val cause: String? = null,
    val details: String? = null,
    val attachments: List<String> = emptyList(),
    /** Playwright reports a test that never got its turn as skipped too, but only a skip that someone wrote has a reason. */
    val unexplained: Boolean = false,
)

/** The report cannot be read, or the command that makes it cannot be built. */
class ReportException(message: String) : Exception(message)

object JUnitReport {
    private val ATTACHMENT = Regex("""\[\[ATTACHMENT\|(.+?)]]""")
    /** Before 1.5x Playwright wrote the place of the test where the message belongs. */
    private val PLACE = Regex("""^\S+:\d+:\d+ .*""")
    private val ERROR_LINE = Regex("""^\s*(\w*Error: .+|Test timeout of .+)""")

    /** [withProject]: name the Playwright project also when all results are from one, because it was chosen for this run. */
    fun read(files: List<Path>, withProject: Boolean = false): List<TestResult> {
        return named(files.flatMap(::readFile), withProject)
    }

    /** Names with the project where it tells tests apart, and with a number where names repeat. */
    fun named(found: List<Pair<String?, TestResult>>, withProject: Boolean): List<TestResult> {
        val named = withProject || found.mapNotNull { it.first }.distinct().size > 1
        val seen = mutableMapOf<String, Int>()
        return found.map { (project, result) ->
            val name = if (named && project != null) "[$project] › ${result.name}" else result.name
            val count = seen.merge(name, 1, Int::plus)!!
            result.copy(name = if (count == 1) name else "$name #$count")
        }
    }

    /** True when the tests in [file] ran before [start], which means that a build tool took the report from a cache. */
    fun isOlderThan(file: Path, start: Instant): Boolean {
        val suites = document(file).ownerDocument.getElementsByTagName("testsuite")
        return (0 until suites.length).map { (suites.item(it) as Element).getAttribute("timestamp") }.any { text ->
            try {
                OffsetDateTime.parse(text).toInstant() < start.minusSeconds(10)
            } catch (_: DateTimeParseException) {
                // Without a zone the time may be off by up to 14 hours.
                runCatching { LocalDateTime.parse(text).toInstant(ZoneOffset.UTC) < start.minus(Duration.ofHours(14)) }.getOrDefault(false)
            }
        }
    }

    /** Results with the Playwright project they ran in, if there is one. */
    private fun readFile(file: Path): List<Pair<String?, TestResult>> {
        val cases = document(file).getElementsByTagName("testcase")
        return (0 until cases.length).map { i ->
            val case = cases.item(i) as Element
            val project = (case.parentNode as? Element)?.getAttribute("hostname")?.ifEmpty { null }.takeIf { isPlaywright(case) }
            project to result(case, file)
        }
    }

    private fun document(file: Path): Element {
        return try {
            // No document type means no entities, so a report cannot make Runner read other files.
            val factory = DocumentBuilderFactory.newInstance().apply { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            file.inputStream().use { factory.newDocumentBuilder().apply { setErrorHandler(DefaultHandler()) }.parse(it) }.documentElement
        } catch (e: SAXException) {
            throw ReportException("The report ${file.name} is damaged: ${e.message}")
        } catch (e: IOException) {
            throw ReportException("The report ${file.name} cannot be read: ${e.message}")
        }
    }

    private fun isPlaywright(case: Element) = Regex("""\.[cm]?[jt]sx?$""").containsMatchIn(case.getAttribute("classname"))

    private fun result(case: Element, file: Path): TestResult {
        val group = case.getAttribute("classname")
        val title = case.getAttribute("name").removeSuffix("()")
        val name = when { group.isEmpty() -> title; isPlaywright(case) -> "$group › $title"; else -> "$group.$title" }
        val failure = case.child("failure") ?: case.child("error")
        val text = failure?.textContent?.trim('\n', '\r')
        return TestResult(
            name = name,
            status = when { failure != null -> TestStatus.FAILED; case.child("skipped") != null -> TestStatus.SKIPPED; else -> TestStatus.PASSED },
            seconds = case.getAttribute("time").replace(",", "").toDoubleOrNull() ?: 0.0,
            cause = failure?.let { cause(it.getAttribute("message"), text.orEmpty()) },
            details = text?.let(::plainDetails)?.ifBlank { null },
            attachments = case.child("system-out")?.textContent.orEmpty().let(ATTACHMENT::findAll)
                .map { file.toAbsolutePath().parent.resolve(it.groupValues[1]).normalize().toString() }.distinct().toList(),
            unexplained = isPlaywright(case) && case.child("skipped") != null && case.getElementsByTagName("property").let { all -> (0 until all.length).none { (all.item(it) as Element).getAttribute("name") in setOf("skip", "fixme") } },
        )
    }

    /** Playwright adds rulers and a list of attachments, which Runner shows in its own way. */
    private fun plainDetails(text: String): String {
        if ('─' !in text) return text
        val lines = text.substringBefore("\n    attachment #1").lines().map { it.replace(Regex(" ?─{3,}$"), "").trimEnd() }
        return lines.drop(if (lines.first().contains(" › ")) 1 else 0).joinToString("\n").trimIndent().trim('\n')
    }

    fun causeOf(text: String): String = cause("", text)

    private val CHECK = Regex("""expect\((?:locator|page|received)\)\.(?:not\.)?\w+\([^)]*\)(?: failed)?$""")

    /** Playwright's first line names only the check. What was wanted and what was there stand below it. */
    private fun cause(message: String, text: String): String = firstLine(message, text).let { line ->
        if (line.startsWith("Test timeout of ")) return listOfNotNull(line, waitedFor(text)).joinToString(" ")
        if (!CHECK.containsMatchIn(line)) return line
        fun after(name: String) = Regex("""(?m)^\s*$name(?: \w+)?:\s*(.+)$""").findAll(text).map { it.groupValues[1].trim() }.firstOrNull { !it.startsWith("expect(") }
        val place = after("Locator")?.let(StepText::element)
        val expected = after("Expected"); val actual = after("Received") ?: after("Error")
        if (expected == null && actual == null) line
        else listOfNotNull(place, listOfNotNull(expected?.let { "expected $it" }, actual?.let { "got $it" }).joinToString(", ")).joinToString(": ")
    }

    /** What a test was doing when its time ran out, and what stood in the way: `tap menu: element is outside of the viewport`. */
    private fun waitedFor(text: String): String? {
        val action = Regex("""(?m)^\s*Error: (?:locator|page|frame)\.(\w+):""").find(text)?.groupValues?.get(1) ?: return null
        val place = Regex("""(?m)^\s*- waiting for (.+)$""").find(text)?.groupValues?.get(1)?.trim()?.let(StepText::element)?.replace(Regex("""^locator\((["'`])(.*)\1\)$"""), "$2") ?: return null
        val obstacle = Regex("""(?m)^\s*(?:\d+ × )?-?\s*(element is (?:not|outside).*|.+ intercepts pointer events)$""").findAll(text).lastOrNull()?.groupValues?.get(1)
        return "$action $place: ${obstacle?.trim() ?: if ("locator resolved to" in text) "it did not finish" else "not found"}"
    }

    private fun firstLine(message: String, text: String): String {
        val given = message.lineSequence().firstOrNull { it.isNotBlank() }?.trim()
        if (given != null && !PLACE.matches(given)) return given
        return text.lineSequence().firstNotNullOfOrNull { ERROR_LINE.find(it)?.groupValues?.get(1) }
            ?: given ?: text.lineSequence().firstOrNull { it.isNotBlank() }?.trim() ?: "No reason given."
    }

    private fun Element.child(tag: String): Element? =
        generateSequence(firstChild) { it.nextSibling }.firstOrNull { it.nodeType == Node.ELEMENT_NODE && it.nodeName == tag } as Element?
}
