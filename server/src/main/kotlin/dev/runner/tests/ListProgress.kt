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
    private val statuses = mutableMapOf<String, TestStatus>()
    private var total: Int? = null

    /** The counts so far, or null when [line] says nothing about them. */
    fun read(line: String): TestCounts? {
        val start = RUNNING.find(line)
        if (start != null) total = start.groupValues[1].toInt()
        else {
            val (mark, test) = TEST.find(line)?.destructured ?: return null
            statuses[test] = when (mark) { "✓", "ok" -> TestStatus.PASSED; "-" -> TestStatus.SKIPPED; else -> TestStatus.FAILED }
        }
        return TestCounts.of(statuses.values, total)
    }

    private companion object {
        val RUNNING = Regex("""^Running (\d+) tests? using""")
        val TEST = Regex("""^\s*(✓|✘|ok|x|-)\s+\d+ (.+?)(?: \(retry #\d+\))?(?: \([\d.]+m?s?\))?$""")
    }
}
