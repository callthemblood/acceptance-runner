package dev.runner.run

import dev.runner.config.ProjectConfig
import dev.runner.store.RunStore
import dev.runner.tests.TestResult
import dev.runner.tests.TestStatus
import dev.runner.tests.withoutProject

class FailureClassifier(private val store: RunStore) {
    /** [sameApplication]: the commits say what was tested. They do not for an address where someone else deploys. */
    fun label(run: Run, config: ProjectConfig, results: List<TestResult>, sameApplication: Boolean): List<LabeledResult> {
        val passedBefore by lazy { if (sameApplication) store.passedOnSameCommits(run) else emptySet() }
        // A mark without a Playwright project is for all of them.
        fun isAbout(mark: String, test: String) = mark == test || mark == test.withoutProject() || (!test.startsWith("[") && mark.withoutProject() == test)
        return results.map { result ->
            LabeledResult(result, when {
                result.status != TestStatus.FAILED -> null
                config.knownFailures.any { isAbout(it.test, result.name) && result.cause.orEmpty().startsWith(it.cause.orEmpty()) } -> FailureLabel.KNOWN
                config.flakyTests.any { isAbout(it.test, result.name) } -> FailureLabel.FLAKY
                result.name in passedBefore -> FailureLabel.FLAKY
                else -> FailureLabel.NEW
            })
        }
    }
}
