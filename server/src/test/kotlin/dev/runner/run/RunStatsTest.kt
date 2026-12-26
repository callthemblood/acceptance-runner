package dev.runner.run

import dev.runner.evidence.Evidence
import dev.runner.evidence.FailedRequest
import dev.runner.evidence.FailureKind
import dev.runner.evidence.PageLoad
import dev.runner.evidence.RequestCount
import dev.runner.tests.Selection
import dev.runner.tests.TestResult
import dev.runner.tests.TestStatus
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RunStatsTest {
    private fun run(id: Long, tests: Double) = Run(id, 1, "e2e", null, Selection.All, emptyList(), RunStatus.PASSED, null,
        listOf(StageState(Stage.BUILD, StageStatus.DONE, 10.0), StageState(Stage.TESTS, StageStatus.DONE, tests)), Instant.EPOCH, null)
    private fun result(name: String, seconds: Double, status: TestStatus = TestStatus.PASSED, kind: FailureKind? = null) = LabeledResult(TestResult(name, status, seconds), null, kind)

    @Test fun `times leave out skipped tests`() {
        val results = (1..20).map { result("t$it", it.toDouble()) } + result("f", 30.0, TestStatus.FAILED, FailureKind.TIMEOUT) + result("s", 0.0, TestStatus.SKIPPED)
        val stats = RunStats.of(run(2, 120.0), results, emptyMap(), run(1, 60.0) to listOf(result("a", 4.0), result("b", 2.0, TestStatus.FAILED)))!!
        assertEquals(listOf(22, 21, 20, 1), listOf(stats.total, stats.executed, stats.passed, stats.failed))
        assertEquals(listOf(240.0 / 21, 11.0, 19.0, 20.0, 1.0, 30.0), listOf(stats.averageSeconds, stats.medianSeconds, stats.p90Seconds, stats.p95Seconds, stats.minSeconds, stats.maxSeconds))
        assertEquals("f" to "t1", stats.slowest.first().name to stats.fastest!!.name)
        assertEquals(listOf(130.0, 240.0, 10.5, 2.0), listOf(stats.wallSeconds, stats.testSeconds, stats.perMinute, stats.parallel))
        assertEquals(mapOf(FailureKind.TIMEOUT to 1), stats.kinds)
        assertEquals(PreviousRun(1, 0.5, 3.0, 70.0), stats.previous)
        assertNull(stats.pages); assertNull(stats.requests)
    }

    @Test fun `pages are put together by address`() {
        val evidence = mapOf(
            "a" to Evidence(browser = "Chrome 1", pages = listOf(PageLoad("http://x/leads/12?tab=1", 100.0), PageLoad("http://x/", 50.0)), requests = RequestCount(10, 4, 200.0)),
            "b" to Evidence(browser = "Chrome 1", pages = listOf(PageLoad("http://x/leads/77", 300.0)), requests = RequestCount(5, 1, 50.0), failedRequests = listOf(FailedRequest("GET", "/a", 500), FailedRequest("GET", "/b", 404))),
        )
        val stats = RunStats.of(run(1, 1.0), listOf(result("a", 1.0)), evidence, null)!!
        assertEquals(listOf(PageStats("/leads/…", 2, 200.0, 300.0), PageStats("/", 1, 50.0, 50.0)), stats.pages!!.slowest)
        assertEquals(RequestStats(15, 5, 50.0, 2, 1), stats.requests)
        assertEquals(listOf("Chrome 1"), stats.browsers)
    }

    @Test fun `no results, no numbers`() = assertNull(RunStats.of(run(1, 1.0), emptyList(), emptyMap(), null))
}
