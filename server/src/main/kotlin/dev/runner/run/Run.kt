package dev.runner.run

import dev.runner.evidence.FailureKind
import dev.runner.tests.Selection
import dev.runner.tests.TestResult
import kotlinx.serialization.Serializable
import java.time.Instant

enum class Stage { BRANCHES, BUILD, STARTUP, TESTS, REPORT }
enum class StageStatus { WAITING, RUNNING, DONE, FAILED, SKIPPED }
enum class RunStatus {
    QUEUED, RUNNING, PASSED, FAILED, ERROR, STOPPED, INTERRUPTED;
    val isActive get() = this == QUEUED || this == RUNNING
}
enum class FailureLabel { NEW, KNOWN, FLAKY }

@Serializable data class FolderRef(val folder: String, val branch: String, val sha: String?)
@Serializable data class StageState(val stage: Stage, val status: StageStatus, val seconds: Double? = null)
/** The stages of a run that is over: what did not finish was skipped. */
fun List<StageState>.ended() = map { if (it.status == StageStatus.WAITING || it.status == StageStatus.RUNNING) it.copy(status = StageStatus.SKIPPED) else it }

/** [refs]: folder key to branch, so that tests can come from another branch of the same repository. */
@Serializable data class RunRequest(
    val projectId: Long,
    val refs: Map<String, String>,
    val testsFolder: String,
    val environment: String? = null,
    val selection: Selection = Selection.All,
    val confirmed: Boolean = false,
    /** Folder key to commit, to run exactly what an earlier run had. Folders that are absent use the last commit of their branch. */
    val commits: Map<String, String> = emptyMap(),
    /** Why the run exists when nobody pressed Start: `Nightly run` or `Repeat of run 12`. */
    val origin: String? = null,
    /** What to test on: a device for Appium, a project of the Playwright configuration, or a name that the tests know. */
    val target: String? = null,
    /** End the tests after this many failures. */
    val maxFailures: Int? = null,
)

data class LabeledResult(val result: TestResult, val label: FailureLabel?, val kind: FailureKind? = null)

data class Run(
    val id: Long,
    val projectId: Long,
    val testsFolder: String,
    val environment: String?,
    val selection: Selection,
    val refs: List<FolderRef>,
    val status: RunStatus,
    val reason: String?,
    val stages: List<StageState>,
    val createdAt: Instant,
    val finishedAt: Instant?,
    val exitCode: Int? = null,
    /** How many tests there should have been, when that is known and fewer have run. */
    val expectedTests: Int? = null,
    val origin: String? = null,
    val target: String? = null,
    val maxFailures: Int? = null,
) {
    /** How often each chosen test runs. More than once means a check of its stability. */
    val times get() = (selection as? Selection.Names)?.times ?: 1
}
