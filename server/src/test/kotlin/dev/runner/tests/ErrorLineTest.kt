package dev.runner.tests

import kotlin.test.Test
import kotlin.test.assertEquals

class ErrorLineTest {
    private fun of(vararg lines: String) = ErrorLine().also { lines.forEach(it::read) }.text

    @Test fun `finds the line that says what went wrong`() {
        assertEquals("Execution failed for task ':test'.", of("> Task :test FAILED", "* What went wrong:", "Execution failed for task ':test'.", "Error: later"))
        assertEquals("Missing script: \"build\"", of("npm error Missing script: \"build\"", "npm error A complete log of this run can be found in: /x.log")?.removePrefix("npm error "))
        assertEquals("sh: flutter: command not found", of("$ flutter build", "sh: flutter: command not found"))
        assertEquals("a.ts(3,1): error TS2304: Cannot find name 'x'.", of("a.ts(3,1): error TS2304: Cannot find name 'x'."))
        assertEquals(null, of("0 errors", "No Error here"))
    }
}
