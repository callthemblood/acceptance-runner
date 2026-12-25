package dev.runner.tests

/** [total] is null while nobody knows it. */
data class TestCounts(val passed: Int, val failed: Int, val skipped: Int, val total: Int? = null) {
    companion object {
        fun of(statuses: Collection<TestStatus>, total: Int? = null) =
            TestCounts(statuses.count { it == TestStatus.PASSED }, statuses.count { it == TestStatus.FAILED }, statuses.count { it == TestStatus.SKIPPED }, total)
    }
}

/** Follows the lines of Playwright's `list` reporter. */
class ListProgress {
    private val statuses = LinkedHashMap<String, TestStatus>()
    private val seconds = mutableMapOf<String, Double>()
    var total: Int? = null
        private set
    /** Tests that never got their turn, because the run stopped early or an earlier step of their group failed. */
    var didNotRun = 0
        private set

    /** What the lines say about each test, for when the report was never written. Names are as in the report. */
    @Synchronized fun results(): List<TestResult> {
        val tests = statuses.map { (line, status) ->
            val parts = line.split(" › ")
            val project = parts.first().takeIf { it.startsWith("[") }
            val (file, titles) = parts.drop(if (project == null) 0 else 1).let { it.first().replace(Regex(":\\d+:\\d+$"), "") to it.drop(1) }
            project to TestResult((listOf(file) + titles).joinToString(" › "), status, seconds[line] ?: 0.0, cause = "The run ended before the report was written.".takeIf { status == TestStatus.FAILED })
        }
        val repeated = tests.groupingBy { it.second.name }.eachCount().filterValues { it > 1 }.keys
        return tests.map { (project, result) -> if (result.name in repeated && project != null) result.copy(name = "$project › ${result.name}") else result }
    }

    /** The counts so far, or null when [line] says nothing about them. */
    @Synchronized fun read(line: String): TestCounts? {
        MISSED.find(line)?.let { didNotRun = it.groupValues[1].toInt(); return null }
        val start = RUNNING.find(line)
        if (start != null) total = start.groupValues[1].toInt()
        else {
            val (mark, test, time, unit) = TEST.find(line)?.destructured ?: return null
            time.toDoubleOrNull()?.let { seconds[test] = when (unit) { "ms" -> it / 1000; "m" -> it * 60; else -> it } }
            statuses[test] = when (mark) { "✓", "ok" -> TestStatus.PASSED; "-" -> TestStatus.SKIPPED; else -> TestStatus.FAILED }
        }
        return TestCounts.of(statuses.values, total)
    }

    private companion object {
        val RUNNING = Regex("""^Running (\d+) tests? using""")
        val MISSED = Regex("""^\s+(\d+) did not run$""")
        val TEST = Regex("""^\s*(✓|✘|ok|x|-)\s+\d+ (.+?)(?: \(retry #\d+\))?(?: \(([\d.]+)(ms|s|m)\))?$""")
    }
}
