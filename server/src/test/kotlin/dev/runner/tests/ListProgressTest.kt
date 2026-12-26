package dev.runner.tests

import kotlin.test.Test
import kotlin.test.assertEquals

class ListProgressTest {
    @Test fun `counts playwright lines, and a retry replaces the first try`() {
        val progress = ListProgress()
        val counts = listOf(
            "Running 4 tests using 1 worker",
            "  ✘  1 [desktop] › cart.spec.ts:3:3 › Cart › adds (1) (623ms)",
            "  ✓  2 [desktop] › cart.spec.ts:3:3 › Cart › adds (1) (retry #1) (1.2s)",
            "  -  3 [desktop] › cart.spec.ts:5:8 › Cart › later",
            "  ok 4 cart.spec.ts:4:3 › Cart › opens (1ms)",
            "  - not a test",
        ).mapNotNull(progress::read)
        assertEquals(listOf(TestCounts(0, 0, 0, 4), TestCounts(0, 1, 0, 4), TestCounts(1, 0, 0, 4), TestCounts(1, 0, 1, 4), TestCounts(2, 0, 1, 4)), counts)
    }

    @Test fun `gives results when there is no report`() {
        val progress = ListProgress()
        listOf("  ✓  1 [desktop] › a/cart.spec.ts:3:3 › Cart › adds (1) (623ms)", "  ✘  2 [phone] › a/cart.spec.ts:3:3 › Cart › adds (1) (1.5m)", "  -  3 [phone] › b.spec.ts:1:1 › later").forEach(progress::read)
        assertEquals(
            listOf(Triple("[desktop] › a/cart.spec.ts › Cart › adds (1)", TestStatus.PASSED, 0.623), Triple("[phone] › a/cart.spec.ts › Cart › adds (1)", TestStatus.FAILED, 90.0), Triple("[phone] › b.spec.ts › later", TestStatus.SKIPPED, 0.0)),
            progress.results().map { Triple(it.name, it.status, it.seconds) },
        )
    }

    @Test fun `rounds of one test are kept apart, and files are named as in the report`() {
        val progress = ListProgress()
        listOf("  ✓  1 [phone] › t/a.spec.ts:3:3 › adds (1ms)", "  ✘  2 [phone] › t/a.spec.ts:3:3 › adds (1ms)", "  ✓  3 [phone] › t/a.spec.ts:3:3 › adds (retry #1) (1ms)", "  ✘  4 [phone] › t/a.spec.ts:3:3 › adds (1ms)").forEach(progress::read)
        assertEquals(listOf("[phone] › a.spec.ts › adds" to TestStatus.PASSED, "[phone] › a.spec.ts › adds #2" to TestStatus.PASSED, "[phone] › a.spec.ts › adds #3" to TestStatus.FAILED), progress.results("t/", withProject = true).map { it.name to it.status })
    }
}
