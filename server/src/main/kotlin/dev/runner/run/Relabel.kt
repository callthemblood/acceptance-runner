package dev.runner.run

import dev.runner.config.ProjectConfig
import dev.runner.store.RunStore

/** Applies marks that the user made after the run: labels of its failures, and with them the status of the run. */
fun relabel(store: RunStore, run: Run, config: ProjectConfig): Run {
    if (run.status.isActive) throw InvalidRequest("Run ${run.id} has not finished yet.")
    // A check of stability has its own answer, which no mark changes.
    if (run.times > 1) return run
    val before = store.results(run.id)
    val labeled = FailureClassifier(store).label(run, config, before.map { it.result }, sameApplication = config.startsApplication(run)).zip(before) { new, old -> new.copy(kind = old.kind) }
    store.saveResults(run.id, labeled)
    // Runs from before exit codes were stored: a test that failed also failed the command.
    val code = run.exitCode ?: if (run.status == RunStatus.PASSED || run.status == RunStatus.FAILED) (if (labeled.any { it.label != null }) 1 else 0) else null
    // A stopped or broken run stays what it was. Its tests did not get to say how it ended.
    if (code == null || (run.status != RunStatus.PASSED && run.status != RunStatus.FAILED && run.expectedTests == null)) return run
    if (run.status == RunStatus.STOPPED || run.status == RunStatus.INTERRUPTED) return run
    val (status, reason) = Verdict.of(code, labeled, run.expectedTests, store.fewerThanBefore(run, code, labeled.size), run.reachedLimit(labeled, config.folders[run.testsFolder]?.framework))
    return run.copy(status = status, reason = reason).also(store::update)
}
