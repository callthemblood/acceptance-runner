package dev.runner.run

import dev.runner.config.KnownFailure
import dev.runner.store.RunStore
import dev.runner.tests.TestResult
import dev.runner.tests.TestStatus

class FailureClassifier(private val store: RunStore) {
    fun label(run: Run, known: List<KnownFailure>, results: List<TestResult>): List<LabeledResult> {
        val passedBefore by lazy { store.passedOnSameCommits(run) }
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
