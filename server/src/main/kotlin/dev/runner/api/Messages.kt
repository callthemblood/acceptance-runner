package dev.runner.api

import dev.runner.config.ConfigError
import dev.runner.config.ConfigText
import dev.runner.config.FolderConfig
import dev.runner.config.StartMode
import dev.runner.coverage.Coverage
import dev.runner.evidence.FailureKind
import dev.runner.git.Branch
import dev.runner.run.FailureLabel
import dev.runner.run.FolderRef
import dev.runner.run.LabeledResult
import dev.runner.run.Run
import dev.runner.run.RunEvent
import dev.runner.run.RunStats
import dev.runner.run.RunStatus
import dev.runner.run.StageState
import dev.runner.scan.FolderSuggestion
import dev.runner.scan.SuggestedUse
import dev.runner.store.Counts
import dev.runner.store.Totals
import dev.runner.tests.Selection
import dev.runner.tests.TestStatus
import kotlinx.serialization.Serializable

// The same shapes as in web/src/api/types.ts.

@Serializable data class Problem(val error: String, val message: String)
@Serializable data class CommandsProblem(val error: String, val message: String, val commands: List<String>, val hash: String)
@Serializable data class ChangedProblem(val error: String, val message: String, val text: String, val hash: String)
@Serializable data class InvalidProblem(val error: String, val message: String, val errors: List<ErrorMessage>)

@Serializable data class AddProject(val configPath: String)
@Serializable data class SaveConfig(val text: String, val baseHash: String)
@Serializable data class Approve(val hash: String)
@Serializable data class ScanFolders(val branch: String)

@Serializable data class ErrorMessage(val line: Int?, val field: String, val message: String)
fun ConfigError.toMessage() = ErrorMessage(line, field, message)

@Serializable data class ConfigMessage(val text: String, val hash: String, val errors: List<ErrorMessage>)
fun ConfigText.toMessage() = ConfigMessage(text, hash, errors.map { it.toMessage() })

@Serializable data class BranchMessage(val name: String, val sha: String)
fun Branch.toMessage() = BranchMessage(name, sha)

@Serializable data class SuggestionMessage(val path: String, val kind: String, val reason: String, val use: SuggestedUse, val config: Map<String, String>?)
fun FolderSuggestion.toMessage() = SuggestionMessage(path, kind, reason, use, config?.fields())

/** Names as in runner.yaml. Without repo, path and use: the page sets those itself. */
private fun FolderConfig.fields(): Map<String, String> = listOf(
    "build" to build, "start" to "by-tests".takeIf { start == StartMode.BY_TESTS }, "pages" to pages, "framework" to framework, "install" to install,
    "run" to run, "results" to results, "artifacts" to artifacts, "page_objects" to pageObjects,
).mapNotNull { (name, value) -> value?.let { name to it } }.toMap()

@Serializable data class RunMessage(
    val id: Long, val projectId: Long, val status: RunStatus, val reason: String?, val testsFolder: String, val environment: String?,
    val refs: List<FolderRef>, val stages: List<StageState>, val counts: Counts?, val createdAt: String, val finishedAt: String?,
    /** The number of chosen tests, or null when all ran. */
    val chosenTests: Int?, val expectedTests: Int?, val origin: String?, val averageSeconds: Double?,
    val target: String?, val times: Int, val maxFailures: Int?,
)
fun Run.toMessage(totals: Totals?) = RunMessage(
    id, projectId, status, reason, testsFolder, environment, refs, stages, totals?.counts, createdAt.toString(), finishedAt?.toString(),
    (selection as? Selection.Names)?.names?.size, expectedTests, origin, totals?.averageSeconds, target, times, maxFailures,
)

@Serializable data class ResultMessage(
    val name: String, val status: TestStatus, val seconds: Double, val cause: String?, val details: String?, val attachments: List<String>, val label: FailureLabel?, val kind: FailureKind?,
)
fun LabeledResult.toMessage() = with(result) { ResultMessage(name, status, seconds, cause, details, attachments, label, kind) }

/** [stats] is null when the run has no results. */
@Serializable data class StatsMessage(val stats: RunStats?)
@Serializable data class Repeat(val failed: Boolean = false, val names: List<String>? = null, val confirmed: Boolean = false, val times: Int = 1)
@Serializable data class StartPreset(val name: String, val confirmed: Boolean = false)
@Serializable data class ShowTrace(val path: String)
@Serializable data class ScanCoverage(val branches: Map<String, String> = emptyMap())

@Serializable data class PresetMessage(val name: String, val tests: String, val environment: String?, val branches: Map<String, String>, val target: String?, val schedule: String?, val days: List<String>, val next: String?)

@Serializable data class HistoryRun(val id: Long, val status: RunStatus, val createdAt: String, val branch: String?)
@Serializable data class HistoryOutcome(val status: TestStatus, val label: FailureLabel?, val seconds: Double)
/** [outcomes] are in the order of the runs, null where the test did not take part. */
@Serializable data class TestHistory(val name: String, val outcomes: List<HistoryOutcome?>, val passRate: Double?, val averageSeconds: Double?, val lastCause: String?)
@Serializable data class TestsMessage(val runs: List<HistoryRun>, val tests: List<TestHistory>)

@Serializable data class CoverageMessage(val coverage: Coverage?, val unlinked: List<String>, val last: Map<String, TestStatus>)

@Serializable data class LogMessage(val from: Int, val lines: List<String>)
@Serializable data class LogLine(val source: String, val n: Int, val line: String)
@Serializable data class ProgressMessage(val passed: Int, val failed: Int, val skipped: Int, val total: Int?)
@Serializable data class FinishedMessage(val status: RunStatus, val reason: String?)

/** The name of the event and its data. */
fun RunEvent.toMessage(): Pair<String, String> = when (this) {
    is RunEvent.StageChanged -> "stage" to JSON.encodeToString(state)
    is RunEvent.Log -> "log" to JSON.encodeToString(LogLine(source, n, line))
    is RunEvent.Progress -> "progress" to JSON.encodeToString(ProgressMessage(passed, failed, skipped, total))
    is RunEvent.Finished -> "finished" to JSON.encodeToString(FinishedMessage(status, reason))
}
