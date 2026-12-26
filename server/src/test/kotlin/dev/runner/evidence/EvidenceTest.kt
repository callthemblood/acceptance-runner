package dev.runner.evidence

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.toPath
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EvidenceTest {
    @TempDir lateinit var temp: Path
    private val trace by lazy { TraceReader.read(javaClass.getResource("/trace/failed-save.zip")!!.toURI().toPath())!! }

    @Test fun `steps read like instructions and hide passwords`() {
        assertEquals(
            listOf("Open http://shop.test/", "Enter ••• in \"Password\"", "Save the goal", "Check that the status has text \"Saved\""),
            trace.steps.map { it.text },
        )
        assertEquals(listOf(false, false, false, true), trace.steps.map { it.failed })
    }

    @Test fun `the failed requests are found`() {
        assertEquals(listOf("GET http://127.0.0.1:9/dead null net::ERR_UNSAFE_PORT", "POST http://shop.test/api/goals 500 Internal Server Error"),
            trace.failedRequests.map { "${it.method} ${it.url} ${it.status} ${it.error}" })
        assertContains(trace.console, "save failed 500")
        assertEquals(RequestCount(3, 2).let { it.all to it.api }, trace.requests.all to trace.requests.api)
    }

    @Test fun `browser and page load`() {
        assertEquals("Chrome 159", trace.browser); assertEquals("1280 × 720", trace.viewport); assertEquals("Linux", trace.platform)
        assertEquals("http://shop.test/", trace.url)
        assertTrue(trace.pages.single().ms in 1.0..1000.0)
    }

    @Test fun `a file that is not a trace gives nothing`() = assertNull(TraceReader.read(temp.resolve("x.zip").also { it.writeText("no") }))

    @Test fun `a huge trace does not fill the memory`() {
        val file = temp.resolve("trace.zip")
        java.util.zip.ZipOutputStream(java.nio.file.Files.newOutputStream(file)).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("0-trace.trace"))
            zip.write("""{"type":"context-options","browserName":"chromium","platform":"linux"}""".toByteArray() + 10)
            val picture = """{"type":"frame-snapshot","snapshot":{"frameUrl":"http://x/last","html":"""".toByteArray() + ByteArray(3_000_000) { 'a'.code.toByte() } + """"}}""".toByteArray() + 10
            repeat(100) { zip.write(picture) }
        }
        val read = TraceReader.read(file)!!
        assertEquals("Linux" to "http://x/last", read.platform to read.url)
    }

    @Test fun `typed values are hidden in other languages too`() {
        fun fill(target: String) = StepText.of("Fill \"x\"", target, kotlinx.serialization.json.buildJsonObject { put("value", kotlinx.serialization.json.JsonPrimitive("hunter22")) })
        for (target in listOf("getByLabel('Пароль')", "getByLabel('Hasło')", "locator('#pwd')")) assertContains(fill(target), "•••")
        assertContains(fill("getByLabel('Name')"), "hunter22")
    }

    @Test fun `rows of one test do not lend each other steps`() {
        for (n in 1..2) temp.resolve("$n.json").writeText("""{"test":"A.row","evidence":{"browser":"Chrome 1","steps":[{"text":"Row $n"}]}}""")
        assertEquals(emptyList(), EvidenceFiles.read(temp).getValue("A.row").steps)
    }

    @Test fun `files written by tests`() {
        temp.resolve("a.json").writeText("""{"test":"A.x","evidence":{"browser":"chrome 1","steps":[{"text":"Open /"}],"pages":[{"url":"http://x/?access_token=abc&a=1","ms":12.5}],"new":1}}""")
        temp.resolve("b.json").writeText("{broken")
        val read = EvidenceFiles.read(temp)
        assertEquals(setOf("A.x"), read.keys)
        assertEquals("http://x/?access_token=***&a=1", read.getValue("A.x").pages.single().url)
    }

    @Test fun `kinds of failures`() {
        fun kind(cause: String, evidence: Evidence? = null) = FailureKind.of(cause, null, evidence)
        assertEquals(FailureKind.ASSERTION, kind("org.opentest4j.AssertionFailedError: expected: <8> but was: <6>"))
        assertEquals(FailureKind.ELEMENT, kind("org.openqa.selenium.NoSuchElementException: no such element: Unable to locate element"))
        assertEquals(FailureKind.TIMEOUT, kind("org.openqa.selenium.TimeoutException: Expected condition failed"))
        assertEquals(FailureKind.NETWORK, kind("page.goto: net::ERR_CONNECTION_REFUSED at http://localhost"))
        assertEquals(FailureKind.BROWSER, kind("invalid session id: session deleted"))
        assertEquals(FailureKind.NETWORK, kind("expect(locator).toHaveText(expected) failed", trace))
        assertEquals(FailureKind.ASSERTION, kind("expected: <a>", Evidence(failedRequests = listOf(FailedRequest("GET", "/x", 404)))))
    }

    @Test fun `expected and actual`() {
        assertEquals(Outcome("8", "6"), Outcome.of("AssertionFailedError: expected: <8> but was: <6>", null))
        assertEquals(Outcome("\"Basket\"", "\"Cart\""), Outcome.of("failed", "Locator:  locator('h1')\n    Expected: \"Basket\"\n    Received: \"Cart\"\n    Timeout:  300ms"))
        assertEquals(Outcome("\"Saved\"", "The element was not found"), Outcome.of("failed", "Expected: \"Saved\"\nTimeout: 500ms\nError: element(s) not found"))
        assertEquals(Outcome(null, null), Outcome.of("Boom", null))
    }
}
