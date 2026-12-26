package dev.runner.run

import dev.runner.store.RunStore
import dev.runner.tests.Selection
import dev.runner.tests.TestStatus
import dev.runner.tests.withoutNumber

/** What a finished test command means for the run. Used again when the user marks tests afterwards. */
data class Verdict(val status: RunStatus, val reason: String?) {
    companion object {
        /** For tests that ran many times on the same commits, to see whether they can be relied on. */
        fun ofStability(results: List<LabeledResult>, times: Int): Verdict {
            val ran = results.filter { it.result.status != TestStatus.SKIPPED }.groupBy { it.result.name.withoutNumber() }
            if (ran.isEmpty()) return Verdict(RunStatus.ERROR, NONE)
            val failures = ran.mapValues { (_, all) -> all.count { it.result.status == TestStatus.FAILED } }
            val short = ran.values.minOf { it.size }
            val broken = ran.count { (name, all) -> failures.getValue(name) == all.size }; val flaky = failures.count { it.value > 0 } - broken
            return when {
                ran.size == 1 && flaky + broken > 0 -> Verdict(RunStatus.FAILED, "${if (flaky > 0) "Flaky" else "Broken"}: failed ${failures.values.single()} of $short times on the same commits.")
                flaky + broken > 0 -> Verdict(RunStatus.FAILED, "Of ${ran.size} tests, $flaky flaky and $broken broken.")
                short < times -> Verdict(RunStatus.ERROR, "Only $short of $times repeats ran.")
                else -> Verdict(RunStatus.PASSED, "Stable: passed $times of $times times.")
            }
        }

        /** [expected]: how many tests there should have been, when fewer have a result. [limit]: the tests were ended after this many failures. [error]: the line of the log that says why the command failed. [note]: something to know that does not change the verdict. */
        fun of(code: Int, results: List<LabeledResult>, expected: Int?, note: String? = null, limit: Int? = null, error: String? = null): Verdict {
            val new = results.count { it.label == FailureLabel.NEW }
            val missing = when {
                limit != null -> "Stopped after ${if (limit == 1) "the first failure" else "$limit failures"}" + (expected?.let { ", ${results.size} of $it tests ran." } ?: ".")
                else -> expected?.let { "Only ${results.size} of $it tests ran." }
            }
            return when {
                new > 0 -> Verdict(RunStatus.FAILED, listOfNotNull(if (new == 1) "1 new failure." else "$new new failures.", missing ?: note).joinToString(" "))
                results.isEmpty() && code == 0 -> Verdict(RunStatus.FAILED, NONE)
                // A shell adds 128 to the number of the signal that ended a command.
                code > 128 -> Verdict(RunStatus.ERROR, missing ?: "The test command was ended from outside (code $code), so some tests may not have run.")
                missing != null -> Verdict(RunStatus.ERROR, missing)
                results.any { it.result.status == TestStatus.FAILED } -> Verdict(RunStatus.PASSED, note)
                code != 0 -> Verdict(RunStatus.ERROR, "The test command ended with code $code, but no test failed." + error?.let { " $it" }.orEmpty())
                results.none { it.result.status == TestStatus.PASSED } -> Verdict(RunStatus.FAILED, NONE)
                else -> Verdict(RunStatus.PASSED, null)
            }
        }
        private const val NONE = "No tests were executed."
    }
}

/** The limit of failures, when it ended the tests. Playwright says how many it left out; the others are ended by Runner. */
fun Run.reachedLimit(results: List<LabeledResult>, framework: String?): Int? =
    maxFailures?.takeIf { max -> results.count { it.result.status == TestStatus.FAILED } >= max && (expectedTests != null || framework != "playwright") }

/**
 * With other test code nobody knows how many tests there should be. When the command also failed, a drop is worth a look,
 * but it may just as well mean that tests were removed.
 */
fun RunStore.fewerThanBefore(run: Run, code: Int, ran: Int): String? {
    if (code == 0 || run.selection !is Selection.All) return null
    val last = lastComplete(run) ?: return null
    val before = results(last.id).size
    return "$ran tests ran, and $before in run ${last.id} with other test code.".takeIf { ran < before && lastComplete(run, sameTests = true) == null }
}
