package dev.runner.run

import dev.runner.config.KnownFailure
import dev.runner.store.RunStore
import dev.runner.tests.TestResult
import dev.runner.tests.TestStatus

class FailureClassifier(private val store: RunStore) {
    /** [sameApplication]: the commits say what was tested. They do not for an address where someone else deploys. */
    fun label(run: Run, known: List<KnownFailure>, results: List<TestResult>, sameApplication: Boolean): List<LabeledResult> {
        val passedBefore by lazy { if (sameApplication) store.passedOnSameCommits(run) else emptySet() }
        return results.map { result ->
            LabeledResult(result, when {
                result.status != TestStatus.FAILED -> null
                known.any { it.test == result.name && result.cause.orEmpty().startsWith(it.cause) } -> FailureLabel.KNOWN
                result.name in passedBefore -> FailureLabel.FLAKY
                else -> FailureLabel.NEW
            })
        }
    }
}
