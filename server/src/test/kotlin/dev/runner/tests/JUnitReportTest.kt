package dev.runner.tests

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.toPath
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class JUnitReportTest {
    @TempDir lateinit var temp: Path
    private fun fixture(name: String) = javaClass.getResource("/junit/$name")!!.toURI().toPath()
    private fun List<TestResult>.named(name: String) = single { it.name == name }

    @Test fun `reads a gradle report`() {
        val results = JUnitReport.read(listOf(fixture("selenium.xml")))
        assertEquals(listOf("adds item", "removes item", "pays", "later").map { "demo.CartTest.$it" }, results.map { it.name })
        assertEquals(listOf(TestStatus.PASSED, TestStatus.FAILED, TestStatus.FAILED, TestStatus.SKIPPED), results.map { it.status })
        assertEquals(1.25, results[0].seconds)
        assertEquals("org.opentest4j.AssertionFailedError: expected: <0> but was: <1>", results[1].cause)
        assertContains(results[1].details!!, "CartTest.kt:12")
        assertEquals("java.lang.IllegalStateException", results[2].cause)
    }

    @Test fun `reads a playwright report with several projects`() {
        val file = fixture("playwright.xml")
        val results = JUnitReport.read(listOf(file))
        assertEquals(
            listOf("[desktop] › cart.spec.ts › Cart › adds (1)", "[desktop] › cart.spec.ts › Cart › opens", "[desktop] › cart.spec.ts › Cart › later", "[phone] › cart.spec.ts › Cart › opens", "[desktop] › old.spec.ts › shows the total"),
            results.map { it.name },
        )
        val failed = results.first()
        assertEquals("expect(locator).toHaveText(expected) failed", failed.cause)
        val folder = file.parent.parent.resolve("test-results/cart-adds")
        assertEquals(listOf("$folder/test-failed-1.png", "$folder/trace.zip"), failed.attachments)
    }

    @Test fun `older playwright puts the place into the message, so the cause comes from the text`() =
        assertEquals("TimeoutError: locator.click: Timeout 100ms exceeded.", JUnitReport.read(listOf(fixture("playwright.xml"))).named("[desktop] › old.spec.ts › shows the total").cause)

    @Test fun `tests with one name stay apart`() {
        val file = temp.resolve("a.xml").also { it.writeText("<testsuite><testcase classname='A' name='x'/><testcase classname='A' name='x'/></testsuite>") }
        assertEquals(listOf("A.x", "A.x #2"), JUnitReport.read(listOf(file)).map { it.name })
    }

    @Test fun `a broken file is named`() {
        val e = assertFailsWith<ReportException> { JUnitReport.read(listOf(fixture("broken.xml"))) }
        assertContains(e.message!!, "broken.xml")
    }

    @Test fun `an external entity is not read`() {
        temp.resolve("secret").writeText("top-secret")
        val file = temp.resolve("x.xml").also {
            it.writeText("<!DOCTYPE t [<!ENTITY s SYSTEM \"${temp.resolve("secret").toUri()}\">]><testsuite><testcase classname='A' name='x'><failure message='m'>&s;</failure></testcase></testsuite>")
        }
        val e = assertFailsWith<ReportException> { JUnitReport.read(listOf(file)) }
        assertFalse("top-secret" in e.message!!)
    }

    @Test fun `a check of playwright says what it wanted and got`() {
        fun cause(text: String) = java.nio.file.Files.createTempFile("r", ".xml").let { file ->
            file.toFile().writeText("<testsuite><testcase classname='a.spec.ts' name='x'><failure message='expect(locator).toHaveText(expected) failed'><![CDATA[$text]]></failure></testcase></testsuite>")
            JUnitReport.read(listOf(file)).single().cause
        }
        assertEquals("\"status\": expected \"2 to go\", got \"Could not save\"", cause("Error: expect(locator).toHaveText(expected) failed\n\nLocator:  getByTestId('status')\nExpected: \"2 to go\"\nReceived: \"Could not save\"\n"))
        assertEquals("the button \"Pay\": expected visible, got element(s) not found", cause("Error: expect(locator).toBeVisible() failed\n\nLocator: getByRole('button', { name: 'Pay' })\nExpected: visible\nTimeout: 5000ms\nError: element(s) not found\n"))
    }
}
