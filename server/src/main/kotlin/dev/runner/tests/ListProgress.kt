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
    @Synchronized fun results(testDir: String = "", withProject: Boolean = false): List<TestResult> {
        val tests = statuses.map { (key, status) ->
            val line = key.substringBefore('\u0000')
            val parts = line.split(" › ")
            val project = parts.first().takeIf { it.startsWith("[") }
            val (file, titles) = parts.drop(if (project == null) 0 else 1).let { it.first().replace(Regex(":\\d+:\\d+$"), "") to it.drop(1) }.let { (file, titles) -> file.removePrefix(testDir) to titles }
            project to TestResult((listOf(file) + titles).joinToString(" › "), status, seconds[key] ?: 0.0, cause = "The run ended before the tests could say why.".takeIf { status == TestStatus.FAILED })
        }
        val named = withProject || tests.mapNotNull { it.first }.distinct().size > 1
        val seen = mutableMapOf<String, Int>()
        return tests.map { (project, result) ->
            val name = if (named && project != null) "$project › ${result.name}" else result.name
            val count = seen.merge(name, 1, Int::plus)!!
            result.copy(name = if (count == 1) name else "$name #$count")
        }
    }

    /** The counts so far, or null when [line] says nothing about them. */
    @Synchronized fun read(line: String): TestCounts? {
        MISSED.find(line)?.let { didNotRun += it.groupValues[1].toInt(); return null }
        val start = RUNNING.find(line)
        if (start != null) total = start.groupValues[1].toInt()
        else {
            val (mark, title, retry, time, unit) = TEST.find(line)?.destructured ?: return null
            // A retry replaces the first try. The same test without that word is another round of it.
            val before = if (title in statuses) generateSequence(2) { it + 1 }.map { "$title\u0000$it" }.takeWhile { it in statuses }.lastOrNull() ?: title else null
            val test = if (before == null) title else if (retry.isNotEmpty()) before else "$title\u0000${(before.substringAfter('\u0000', "1").toInt()) + 1}"
            time.toDoubleOrNull()?.let { seconds[test] = when (unit) { "ms" -> it / 1000; "m" -> it * 60; else -> it } }
            statuses[test] = when (mark) { "✓", "ok" -> TestStatus.PASSED; "-" -> TestStatus.SKIPPED; else -> TestStatus.FAILED }
        }
        return TestCounts.of(statuses.values, total)
    }

    private companion object {
        val RUNNING = Regex("""^Running (\d+) tests? using""")
        val MISSED = Regex("""^\s+(\d+) (?:did not run|interrupted)$""")
        val TEST = Regex("""^\s*(✓|✘|ok|x|-)\s+\d+ (.+?)( \(retry #\d+\))?(?: \(([\d.]+)(ms|s|m)\))?$""")
    }
}
