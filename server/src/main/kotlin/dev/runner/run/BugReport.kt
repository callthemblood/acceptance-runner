package dev.runner.run

import dev.runner.config.ProjectConfig
import dev.runner.evidence.Evidence
import dev.runner.evidence.FailedRequest
import dev.runner.evidence.FailureKind
import dev.runner.evidence.Outcome
import dev.runner.store.RunStore
import dev.runner.tests.TestResult
import dev.runner.tests.TestStatus
import dev.runner.tests.withoutNumber
import kotlinx.serialization.Serializable

@Serializable data class Fact(val name: String, val value: String)
@Serializable data class FailureReport(
    val test: String, val label: FailureLabel?, val kind: FailureKind,
    val steps: List<String>,
    /** `trace`, `test`, `code`, or null when there are no steps. */
    val stepsFrom: String?,
    val expected: String, val actual: String, val cause: String, val details: String?,
    val requests: List<FailedRequest>, val console: List<String>, val facts: List<Fact>, val attachments: List<String>,
    /** Other tests that failed for the same reason. */
    val alsoIn: List<String> = emptyList(),
)
/** Title and description are the user's to write, so they are not here. */
@Serializable data class BugReport(val run: Long, val facts: List<Fact>, val failures: List<FailureReport>) {
    companion object {
        /**
         * For one test, or without [test] for all new failures of the run, or all failures when none is new.
         * Rounds of one test, and tests that failed for the same reason, are one failure here: they are one bug.
         */
        fun of(store: RunStore, run: Run, config: ProjectConfig?, test: String?): BugReport {
            val failed = store.results(run.id).filter { it.result.status == TestStatus.FAILED }
            val chosen = if (test != null) failed.filter { it.result.name == test }.ifEmpty { throw NotFound("Failed test") } else failed.filter { it.label == FailureLabel.NEW }.ifEmpty { failed }
            if (chosen.isEmpty()) throw InvalidRequest("Run ${run.id} has no failed tests.")
            val evidence = store.evidence(run.id)
            fun name(result: TestResult) = if (run.times > 1) result.name.withoutNumber() else result.name
            val history = store.history(run.projectId, run.testsFolder, 10).map { (_, outcomes) -> outcomes.associateBy { it.name } }
            val environment = run.environment?.let { config?.environments?.get(it) }
            return BugReport(
                run.id,
                facts = listOfNotNull(
                    Fact("Run", "${run.id}, ${run.createdAt}"), run.environment?.let { Fact("Environment", listOfNotNull(it, environment?.url).joinToString(", ")) },
                ) + run.refs.map { Fact("Commit of ${it.folder}", listOfNotNull(it.branch, it.sha?.take(10)).joinToString(" at ")) },
                failures = chosen.groupBy { sameBug(it, name(it.result), evidence[it.result.name], rounds = run.times > 1) }.values.take(50).map { same ->
                    val (result, label, kind) = same.firstOrNull { it.result.attachments.isNotEmpty() } ?: same.first()
                    val test = name(result)
                    val known = evidence[result.name]
                    val outcome = Outcome.of(result.cause, result.details)
                    val past = history.mapNotNull { it[test] }.filter { it.status != TestStatus.SKIPPED }
                    val title = test.substringAfterLast(" › ").substringAfterLast('.')
                    FailureReport(
                        test = test, label = label, kind = kind ?: FailureKind.of(result.cause, result.details, known),
                        steps = known?.steps.orEmpty().let { steps -> steps.take((steps.indexOfFirst { it.failed } + 1).takeIf { it > 0 } ?: steps.size) }.map { it.text },
                        stepsFrom = known?.source?.takeIf { known.steps.isNotEmpty() },
                        expected = outcome.expected ?: "The test passes: ${title.replace('_', ' ')}", actual = outcome.actual ?: plain(result.cause.orEmpty()), cause = result.cause.orEmpty(), details = result.details,
                        requests = known?.failedRequests.orEmpty().sortedByDescending { it.isBroken }, console = known?.console.orEmpty(),
                        facts = listOfNotNull(
                            known?.browser?.let { Fact("Browser", it) }, known?.viewport?.let { Fact("Window", it) }, known?.platform?.let { Fact("System", it) }, known?.url?.let { Fact("Page", it) },
                            store.takeIf { run.times > 1 }?.results(run.id)?.filter { name(it.result) == test }?.let { all -> Fact("Stability check", "Failed ${all.count { it.result.status == TestStatus.FAILED }} of ${all.size} times on the same commits") },
                            Fact("Stability", "Failed ${past.count { it.status == TestStatus.FAILED }} of the last ${past.size} runs").takeIf { past.size > 1 },
                        ),
                        // Playwright writes this one for AI tools.
                        attachments = result.attachments.filterNot { it.endsWith("error-context.md") },
                        alsoIn = same.map { name(it.result) }.distinct() - test,
                    )
                },
            )
        }

        /** Equal for failures that are one bug. When in doubt they differ: a bug that is hidden behind another one is worse than a repetition. */
        private fun sameBug(failure: LabeledResult, name: String, evidence: Evidence?, rounds: Boolean): List<String?> {
            val (result, _, kind) = failure
            fun alike(text: String?) = text?.replace(Regex("""\d+"""), "0")
            val request = evidence?.failedRequests?.firstOrNull { it.isBroken }
            if (request != null && (kind ?: FailureKind.of(result.cause, result.details, evidence)) == FailureKind.NETWORK) return listOf("request", request.method, alike(request.url.substringBefore('?')), request.status?.toString() ?: request.error)
            if (rounds) return listOf("test", name, alike(result.cause), Outcome.of(result.cause, result.details).actual.let(::alike))
            return listOf("result", result.name)
        }

        /** Without the name of the exception's class, which tells a reader nothing. */
        private fun plain(cause: String) = cause.replace(Regex("""^(?:[\w$]+\.)+[\w$]+(?:Error|Exception|Failure)\s*:\s*"""), "").ifEmpty { cause }
    }
}
