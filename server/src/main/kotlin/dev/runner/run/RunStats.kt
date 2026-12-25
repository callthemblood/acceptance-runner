package dev.runner.run

import dev.runner.evidence.Evidence
import dev.runner.evidence.FailureKind
import dev.runner.tests.TestStatus
import kotlinx.serialization.Serializable
import java.net.URI
import kotlin.math.ceil

@Serializable data class TimedTest(val name: String, val seconds: Double)
@Serializable data class PageStats(val url: String, val loads: Int, val averageMs: Double, val maxMs: Double)
@Serializable data class PagesStats(val loads: Int, val averageMs: Double, val medianMs: Double, val p95Ms: Double, val maxMs: Double, val slowest: List<PageStats>)
@Serializable data class RequestStats(val all: Int, val api: Int, val apiAverageMs: Double?, val failed: Int, val broken: Int)
@Serializable data class PreviousRun(val id: Long, val passRate: Double, val averageSeconds: Double, val wallSeconds: Double?)

/** Times are in seconds unless the name says ms. Skipped tests are not in the times. */
@Serializable
data class RunStats(
    val total: Int, val executed: Int, val passed: Int, val failed: Int, val passRate: Double,
    val wallSeconds: Double?, val testSeconds: Double,
    val averageSeconds: Double, val medianSeconds: Double, val p90Seconds: Double, val p95Seconds: Double, val minSeconds: Double, val maxSeconds: Double,
    /** Finished tests for each minute of the tests stage. */
    val perMinute: Double?,
    /** How many tests ran at once on average. */
    val parallel: Double?,
    val slowest: List<TimedTest>, val fastest: TimedTest?,
    /** How many tests have page loads or requests on record. The next two are null when none has. */
    val measuredTests: Int, val pages: PagesStats?, val requests: RequestStats?,
    val browsers: List<String>, val platforms: List<String>, val viewports: List<String>, val kinds: Map<FailureKind, Int>, val previous: PreviousRun?,
) {
    companion object {
        /** Null when the run has no results. */
        fun of(run: Run, results: List<LabeledResult>, evidence: Map<String, Evidence>, previous: Pair<Run, List<LabeledResult>>?): RunStats? {
            if (results.isEmpty()) return null
            val executed = results.map { it.result }.filter { it.status != TestStatus.SKIPPED }
            val times = executed.map { it.seconds }.sorted()
            val passed = executed.count { it.status == TestStatus.PASSED }
            val stage = run.stages.firstOrNull { it.stage == Stage.TESTS }?.seconds?.takeIf { it > 0 }
            val slowest = executed.sortedByDescending { it.seconds }.map { TimedTest(it.name, it.seconds) }
            val measured = evidence.values.filter { it.pages.isNotEmpty() || it.requests.all > 0 }
            val requests = measured.map { it.requests }.filter { it.all > 0 }
            val failures = evidence.values.flatMap { it.failedRequests }
            return RunStats(
                total = results.size, executed = executed.size, passed = passed, failed = executed.size - passed, passRate = share(passed, executed.size),
                wallSeconds = wall(run), testSeconds = times.sum(), averageSeconds = times.mean(), medianSeconds = times.percentile(50), p90Seconds = times.percentile(90),
                p95Seconds = times.percentile(95), minSeconds = times.firstOrNull() ?: 0.0, maxSeconds = times.lastOrNull() ?: 0.0,
                perMinute = stage?.let { executed.size / it * 60 }, parallel = stage?.let { times.sum() / it },
                slowest = slowest.take(10), fastest = slowest.lastOrNull(), measuredTests = measured.size, pages = pages(measured),
                requests = if (requests.isEmpty() && failures.isEmpty()) null else RequestStats(
                    requests.sumOf { it.all }, requests.sumOf { it.api }, requests.sumOf { it.api }.takeIf { it > 0 }?.let { n -> requests.sumOf { it.apiMs } / n }, failures.size, failures.count { it.isBroken },
                ),
                browsers = evidence.values.mapNotNull { it.browser }.distinct(), platforms = evidence.values.mapNotNull { it.platform }.distinct(), viewports = evidence.values.mapNotNull { it.viewport }.distinct(),
                kinds = results.mapNotNull { it.kind }.groupingBy { it }.eachCount(),
                previous = previous?.let { (before, old) ->
                    val ran = old.map { it.result }.filter { it.status != TestStatus.SKIPPED }
                    PreviousRun(before.id, share(ran.count { it.status == TestStatus.PASSED }, ran.size), ran.map { it.seconds }.mean(), wall(before))
                },
            )
        }

        private fun pages(measured: List<Evidence>): PagesStats? {
            val loads = measured.flatMap { it.pages }.ifEmpty { return null }
            val times = loads.map { it.ms }.sorted()
            val byPage = loads.groupBy { address(it.url) }.map { (url, all) -> PageStats(url, all.size, all.map { it.ms }.mean(), all.maxOf { it.ms }) }
            return PagesStats(times.size, times.mean(), times.percentile(50), times.percentile(95), times.last(), byPage.sortedByDescending { it.averageMs }.take(8))
        }

        /** One page, whatever record it shows: without the query, and with numbers and long ids left out. */
        private fun address(url: String): String {
            val path = runCatching { URI(url).path }.getOrNull()?.ifEmpty { "/" } ?: url.substringBefore('?')
            return path.split('/').joinToString("/") { if (it.matches(Regex("\\d+|[0-9a-fA-F-]{16,}"))) "…" else it }
        }

        /** The stages, without the time in the queue. */
        private fun wall(run: Run) = run.stages.mapNotNull { it.seconds }.takeIf { it.isNotEmpty() }?.sum()
        private fun share(part: Int, whole: Int) = if (whole == 0) 0.0 else part.toDouble() / whole
        private fun List<Double>.mean() = if (isEmpty()) 0.0 else sum() / size
        /** The smallest value that at least [percent] of the sorted values do not exceed. */
        private fun List<Double>.percentile(percent: Int) = if (isEmpty()) 0.0 else this[(ceil(percent / 100.0 * size).toInt() - 1).coerceIn(indices)]
    }
}
