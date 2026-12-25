package dev.runner.run

import dev.runner.tests.TestStatus

/** What a finished test command means for the run. Used again when the user marks tests afterwards. */
data class Verdict(val status: RunStatus, val reason: String?) {
    companion object {
        /** [expected]: how many tests there should have been, when fewer have a result. */
        fun of(code: Int, results: List<LabeledResult>, expected: Int?): Verdict {
            val new = results.count { it.label == FailureLabel.NEW }
            val missing = expected?.let { "Only ${results.size} of $it tests ran." }
            return when {
                new > 0 -> Verdict(RunStatus.FAILED, listOfNotNull(if (new == 1) "1 new failure." else "$new new failures.", missing).joinToString(" "))
                results.isEmpty() && code == 0 -> Verdict(RunStatus.FAILED, NONE)
                // A shell adds 128 to the number of the signal that ended a command.
                code > 128 -> Verdict(RunStatus.ERROR, missing ?: "The test command was ended from outside (code $code), so some tests may not have run.")
                missing != null -> Verdict(RunStatus.ERROR, missing)
                results.any { it.result.status == TestStatus.FAILED } -> Verdict(RunStatus.PASSED, null)
                code != 0 -> Verdict(RunStatus.ERROR, "The test command ended with code $code, but no test failed.")
                results.none { it.result.status == TestStatus.PASSED } -> Verdict(RunStatus.FAILED, NONE)
                else -> Verdict(RunStatus.PASSED, null)
            }
        }
        private const val NONE = "No tests were executed."
    }
}
