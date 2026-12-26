package dev.runner.store

import dev.runner.evidence.Evidence
import dev.runner.evidence.FailureKind
import dev.runner.run.FailureLabel
import dev.runner.run.FolderRef
import dev.runner.run.LabeledResult
import dev.runner.run.Run
import dev.runner.run.RunRequest
import dev.runner.run.RunStatus
import dev.runner.run.Stage
import dev.runner.run.StageState
import dev.runner.run.StageStatus
import dev.runner.tests.Selection
import dev.runner.tests.TestResult
import dev.runner.tests.TestStatus
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.sql.ResultSet
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

data class RunFilter(val project: Long? = null, val tests: String? = null, val branch: String? = null, val days: Int? = null)
@Serializable data class Counts(val passed: Int = 0, val new: Int = 0, val known: Int = 0, val flaky: Int = 0, val skipped: Int = 0)
data class Totals(val counts: Counts, val averageSeconds: Double?)
@Serializable data class ResultChange(val name: String, val before: TestStatus?, val after: TestStatus?)
/** [failures] of [runs] on commits where the test also passed. */
@Serializable data class FlakyTest(val name: String, val failures: Int, val runs: Int)
data class TestOutcome(val name: String, val status: TestStatus, val label: FailureLabel?, val seconds: Double, val cause: String?)

class RunStore(private val db: Database, private val clock: () -> Instant = Instant::now) {
    fun create(request: RunRequest): Run = db.transaction {
        val run = Run(
            id = db.query("SELECT COALESCE(MAX(id), 0) + 1 FROM runs") { it.getLong(1) }.single(),
            projectId = request.projectId, testsFolder = request.testsFolder, environment = request.environment, selection = request.selection,
            refs = request.refs.toSortedMap().map { (folder, branch) -> FolderRef(folder, branch, request.commits[folder]) },
            status = RunStatus.QUEUED, reason = null, stages = Stage.entries.map { StageState(it, StageStatus.WAITING) },
            createdAt = clock().truncatedTo(ChronoUnit.MILLIS), finishedAt = null, origin = request.origin, target = request.target, maxFailures = request.maxFailures,
        )
        db.update(
            "INSERT INTO runs (id, project_id, status, tests_folder, environment, selection, stages, created_at, origin, target, max_failures) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            run.id, run.projectId, run.status.name, run.testsFolder, run.environment, Json.encodeToString(run.selection), Json.encodeToString(run.stages), run.createdAt.toEpochMilli(), run.origin, run.target, run.maxFailures,
        )
        saveRefs(run)
        run
    }

    fun update(run: Run) = db.transaction {
        db.update(
            "UPDATE runs SET status = ?, reason = ?, stages = ?, commits = ?, finished_at = ?, exit_code = ?, expected_tests = ? WHERE id = ?",
            run.status.name, run.reason, Json.encodeToString(run.stages), commits(run), run.finishedAt?.toEpochMilli(), run.exitCode, run.expectedTests, run.id,
        )
        saveRefs(run)
    }

    fun get(id: Long): Run? = read("WHERE id = ?", id).singleOrNull()

    fun list(filter: RunFilter): List<Run> {
        val rules = buildList {
            filter.project?.let { add("project_id = ?" to it) }
            filter.tests?.let { add("tests_folder = ?" to it) }
            filter.branch?.let { add("id IN (SELECT run_id FROM run_refs WHERE branch = ?)" to it) }
            filter.days?.let { add("created_at >= ?" to (clock() - Duration.ofDays(it.toLong())).toEpochMilli()) }
        }
        val where = if (rules.isEmpty()) "" else rules.joinToString(" AND ", prefix = "WHERE ") { it.first }
        return read("$where ORDER BY id DESC", *rules.map { it.second as Any }.toTypedArray())
    }

    /** Oldest first. */
    fun withStatus(vararg statuses: RunStatus): List<Run> =
        read("WHERE status IN (${statuses.joinToString { "?" }}) ORDER BY id", *statuses.map { it.name }.toTypedArray())

    fun saveResults(id: Long, results: List<LabeledResult>) = db.transaction {
        db.update("DELETE FROM results WHERE run_id = ?", id)
        db.updateMany(
            "INSERT INTO results (run_id, position, name, status, seconds, cause, details, attachments, label, kind) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            results.mapIndexed { i, (r, label, kind) -> listOf(id, i, r.name, r.status.name, r.seconds, r.cause, r.details, Json.encodeToString(r.attachments), label?.name, kind?.name) },
        )
    }

    fun results(id: Long): List<LabeledResult> = db.query("SELECT * FROM results WHERE run_id = ? ORDER BY position", id) {
        LabeledResult(
            TestResult(
                it.getString("name"), TestStatus.valueOf(it.getString("status")), it.getDouble("seconds"),
                it.getString("cause"), it.getString("details"), Json.decodeFromString(it.getString("attachments")),
            ),
            it.getString("label")?.let(FailureLabel::valueOf), it.getString("kind")?.let(FailureKind::valueOf),
        )
    }

    fun totals(ids: List<Long>): Map<Long, Totals> {
        val averages = ids.chunked(500).flatMap { part ->
            db.query("SELECT run_id, AVG(seconds) FROM results WHERE status <> 'SKIPPED' AND run_id IN (${part.joinToString { "?" }}) GROUP BY run_id", *part.toTypedArray()) { it.getLong(1) to it.getDouble(2) }
        }.toMap()
        return counts(ids).mapValues { Totals(it.value, averages[it.key]) }
    }

    /** Runs without any result are absent. */
    fun counts(ids: List<Long>): Map<Long, Counts> = ids.chunked(500).flatMap { part ->
        db.query("SELECT run_id, status, label, COUNT(*) AS n FROM results WHERE run_id IN (${part.joinToString { "?" }}) GROUP BY run_id, status, label", *part.toTypedArray()) {
            Triple(it.getLong("run_id"), TestStatus.valueOf(it.getString("status")) to it.getString("label")?.let(FailureLabel::valueOf), it.getInt("n"))
        }
    }.groupBy { it.first }.mapValues { (_, rows) ->
        rows.fold(Counts()) { c, (_, kind, n) ->
            when (kind.first) {
                TestStatus.PASSED -> c.copy(passed = c.passed + n)
                TestStatus.SKIPPED -> c.copy(skipped = c.skipped + n)
                TestStatus.FAILED -> when (kind.second) {
                    FailureLabel.KNOWN -> c.copy(known = c.known + n)
                    FailureLabel.FLAKY -> c.copy(flaky = c.flaky + n)
                    FailureLabel.NEW, null -> c.copy(new = c.new + n)
                }
            }
        }
    }

    fun compare(a: Long, b: Long): List<ResultChange> {
        val before = statuses(a); val after = statuses(b)
        // A run of chosen tests says nothing about the others.
        val names = if (listOf(a, b).any { get(it)?.selection is Selection.Names }) before.keys intersect after.keys else before.keys + after.keys
        return names.sorted().map { ResultChange(it, before[it], after[it]) }.filter { it.before != it.after }
    }

    /** Tests that both passed and failed on the same commits in the same environment, where only chance can make the difference. */
    fun flaky(projectId: Long, lastRuns: Int = 30, sameApplication: (Run) -> Boolean = { true }): List<FlakyTest> {
        val runs = db.query(
            "SELECT id, tests_folder, COALESCE(environment, '') || ' ' || COALESCE(target, ''), commits FROM runs WHERE project_id = ? AND commits IS NOT NULL AND id IN (SELECT run_id FROM results) ORDER BY id DESC LIMIT ?", projectId, lastRuns,
        ) { it.getLong(1) to Triple(it.getString(2), it.getString(3), it.getString(4)) }
            .filter { (id) -> get(id)?.let { it.times == 1 && sameApplication(it) } == true }
        return runs.reversed().groupBy({ it.second }, { it.first }).values.filter { it.size > 1 }.flatMap { same ->
            same.flatMap { statuses(it).entries }.filter { it.value != TestStatus.SKIPPED }.groupBy({ it.key }, { it.value }).filterValues { it.distinct().size > 1 }.entries
        }.groupBy({ it.key }, { it.value })
            .map { (name, groups) -> FlakyTest(name, groups.sumOf { history -> history.count { it == TestStatus.FAILED } }, groups.sumOf { it.size }) }
            .sortedWith(compareByDescending<FlakyTest> { it.failures }.thenBy { it.name })
    }

    /** The last runs with results, newest first, each with the outcome of every test. */
    fun history(projectId: Long, testsFolder: String?, runs: Int): List<Pair<Run, List<TestOutcome>>> =
        list(RunFilter(project = projectId, tests = testsFolder)).asSequence().filter { it.times == 1 }.map { run -> run to outcomes(run.id) }.filter { it.second.isNotEmpty() }.take(runs).toList()

    private fun outcomes(id: Long): List<TestOutcome> = db.query("SELECT name, status, label, seconds, cause FROM results WHERE run_id = ? ORDER BY position", id) {
        TestOutcome(it.getString(1), TestStatus.valueOf(it.getString(2)), it.getString(3)?.let(FailureLabel::valueOf), it.getDouble(4), it.getString(5))
    }

    /** The last run before [run] that ran everything to its end with the same tests folder and environment, and with [sameTests] also with the same test code. */
    fun lastComplete(run: Run, sameTests: Boolean = false): Run? = list(RunFilter(project = run.projectId, tests = run.testsFolder)).firstOrNull {
        fun code(of: Run) = of.refs.firstOrNull { ref -> ref.folder == run.testsFolder }?.sha
        it.id < run.id && it.environment == run.environment && it.target == run.target && (!sameTests || code(it) == code(run)) && it.selection is Selection.All && it.expectedTests == null && (it.status == RunStatus.PASSED || it.status == RunStatus.FAILED) &&
            (it.maxFailures == null || outcomes(it.id).count { r -> r.status == TestStatus.FAILED } < it.maxFailures)
    }

    /** The last run before [run] in which everything passed, on the same environment and device. */
    fun lastGreen(run: Run): Run? = list(RunFilter(project = run.projectId, tests = run.testsFolder)).firstOrNull {
        it.id < run.id && it.status == RunStatus.PASSED && it.selection is Selection.All && it.environment == run.environment && it.target == run.target
    }

    fun saveEvidence(id: Long, evidence: Map<String, Evidence>) = db.transaction {
        db.update("DELETE FROM evidence WHERE run_id = ?", id)
        db.updateMany("INSERT INTO evidence (run_id, name, data) VALUES (?, ?, ?)", evidence.map { (name, data) -> listOf(id, name, Json.encodeToString(data)) })
    }
    fun evidence(id: Long): Map<String, Evidence> =
        db.query("SELECT name, data FROM evidence WHERE run_id = ?", id) { it.getString(1) to Json.decodeFromString<Evidence>(it.getString(2)) }.toMap()

    fun passedOnSameCommits(run: Run): Set<String> {
        val commits = commits(run) ?: return emptySet()
        return db.query(
            """SELECT DISTINCT r.name FROM results r JOIN runs u ON u.id = r.run_id
               WHERE r.status = 'PASSED' AND u.id < ? AND u.project_id = ? AND u.tests_folder = ? AND COALESCE(u.environment, '') = ? AND COALESCE(u.target, '') = ? AND u.commits = ?""",
            run.id, run.projectId, run.testsFolder, run.environment.orEmpty(), run.target.orEmpty(), commits,
        ) { it.getString(1) }.toSet()
    }

    /** For runs whose files are deleted. */
    fun forgetAttachments(id: Long) { db.update("UPDATE results SET attachments = '[]' WHERE run_id = ?", id) }

    private fun statuses(id: Long): Map<String, TestStatus> =
        db.query("SELECT name, status FROM results WHERE run_id = ?", id) { it.getString(1) to TestStatus.valueOf(it.getString(2)) }.toMap()

    private fun commits(run: Run): String? =
        run.refs.takeIf { refs -> refs.isNotEmpty() && refs.all { it.sha != null } }?.sortedBy { it.folder }?.joinToString(" ") { "${it.folder}=${it.sha}" }

    private fun saveRefs(run: Run) {
        db.update("DELETE FROM run_refs WHERE run_id = ?", run.id)
        db.updateMany("INSERT INTO run_refs (run_id, folder, branch, sha) VALUES (?, ?, ?, ?)", run.refs.map { listOf(run.id, it.folder, it.branch, it.sha) })
    }

    private fun read(rest: String, vararg values: Any?): List<Run> = db.transaction {
        val runs = db.query("SELECT * FROM runs $rest", *values, read = ::run)
        val refs = runs.chunked(500).flatMap { part ->
            db.query("SELECT * FROM run_refs WHERE run_id IN (${part.joinToString { "?" }}) ORDER BY folder", *part.map { it.id }.toTypedArray()) {
                it.getLong("run_id") to FolderRef(it.getString("folder"), it.getString("branch"), it.getString("sha"))
            }
        }.groupBy({ it.first }, { it.second })
        runs.map { it.copy(refs = refs[it.id].orEmpty()) }
    }

    private fun run(row: ResultSet) = Run(
        id = row.getLong("id"), projectId = row.getLong("project_id"), testsFolder = row.getString("tests_folder"), environment = row.getString("environment"),
        selection = Json.decodeFromString(row.getString("selection")), refs = emptyList(), status = RunStatus.valueOf(row.getString("status")),
        reason = row.getString("reason"), stages = Json.decodeFromString(row.getString("stages")), createdAt = Instant.ofEpochMilli(row.getLong("created_at")),
        finishedAt = row.getLong("finished_at").takeIf { !row.wasNull() }?.let(Instant::ofEpochMilli),
        exitCode = row.getInt("exit_code").takeIf { !row.wasNull() }, expectedTests = row.getInt("expected_tests").takeIf { !row.wasNull() }, origin = row.getString("origin"), target = row.getString("target"),
        maxFailures = row.getInt("max_failures").takeIf { !row.wasNull() },
    )
}
