package dev.runner.store

import dev.runner.run.FailureLabel
import dev.runner.run.FolderRef
import dev.runner.run.LabeledResult
import dev.runner.run.Run
import dev.runner.run.RunRequest
import dev.runner.run.RunStatus
import dev.runner.run.Stage
import dev.runner.run.StageStatus
import dev.runner.tests.Selection
import dev.runner.tests.TestResult
import dev.runner.tests.TestStatus
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RunStoreTest {
    @TempDir lateinit var home: Path
    private lateinit var db: Database
    private lateinit var store: RunStore
    private var now = Instant.parse("2026-12-01T10:00:00Z")

    @BeforeTest fun open() { db = Database(home.resolve("runner.db")); store = RunStore(db) { now } }
    @AfterTest fun close() = db.close()

    private fun request(project: Long = 1, tests: String = "e2e", branch: String = "main", selection: Selection = Selection.All) =
        RunRequest(project, mapOf("web" to branch, tests to "main"), tests, "local", selection)
    private fun result(name: String, status: TestStatus = TestStatus.PASSED, label: FailureLabel? = null) = LabeledResult(TestResult(name, status, 1.0), label)
    private fun finished(vararg results: Pair<String, TestStatus>, request: RunRequest = request()): Run {
        val run = store.create(request).copy(status = RunStatus.PASSED, finishedAt = now)
        store.update(run)
        store.saveResults(run.id, results.map { result(it.first, it.second) })
        return run
    }

    @Test fun `a run and its results survive a restart`() {
        val created = store.create(request(selection = Selection.Names(listOf("A.x"))))
        assertEquals(RunStatus.QUEUED, created.status)
        assertEquals(Stage.entries.map { it to StageStatus.WAITING }, created.stages.map { it.stage to it.status })
        val run = created.copy(
            status = RunStatus.FAILED, reason = "why", refs = listOf(FolderRef("e2e", "main", "s2"), FolderRef("web", "main", "s1")),
            stages = created.stages.map { it.copy(status = StageStatus.DONE, seconds = 1.5) }, finishedAt = now.plusSeconds(5),
        )
        store.update(run)
        val failed = LabeledResult(TestResult("A.x", TestStatus.FAILED, 0.5, "cause", "details", listOf("0/shot.png")), FailureLabel.NEW)
        store.saveResults(run.id, listOf(failed, result("A.y")))

        db.close(); open()
        assertEquals(run, store.get(run.id))
        assertEquals(listOf(failed, result("A.y")), store.results(run.id))
        assertNull(store.get(99))
    }

    @Test fun `counts follow the labels`() {
        val run = store.create(request())
        assertNull(store.counts(listOf(run.id))[run.id])
        store.saveResults(run.id, listOf(
            result("a"), result("b", TestStatus.SKIPPED), result("c", TestStatus.FAILED, FailureLabel.NEW),
            result("d", TestStatus.FAILED, FailureLabel.KNOWN), result("e", TestStatus.FAILED, FailureLabel.FLAKY), result("f"),
        ))
        assertEquals(Counts(passed = 2, new = 1, known = 1, flaky = 1, skipped = 1), store.counts(listOf(run.id))[run.id])
    }

    @Test fun `list is filtered, newest first`() {
        val old = store.create(request()).id
        now += Duration.ofDays(10)
        val api = store.create(request(tests = "api")).id
        val fix = store.create(request(branch = "fix/a")).id
        store.create(request(project = 2))
        assertEquals(listOf(fix, api, old), store.list(RunFilter(project = 1)).map { it.id })
        assertEquals(listOf(api), store.list(RunFilter(project = 1, tests = "api")).map { it.id })
        assertEquals(listOf(fix), store.list(RunFilter(branch = "fix/a")).map { it.id })
        assertEquals(listOf(fix, api), store.list(RunFilter(project = 1, days = 7)).map { it.id })
    }

    @Test fun `comparison shows only what changed`() {
        val a = finished("same" to TestStatus.PASSED, "broke" to TestStatus.PASSED, "gone" to TestStatus.PASSED)
        val b = finished("same" to TestStatus.PASSED, "broke" to TestStatus.FAILED, "added" to TestStatus.PASSED)
        assertEquals(
            listOf(ResultChange("added", null, TestStatus.PASSED), ResultChange("broke", TestStatus.PASSED, TestStatus.FAILED), ResultChange("gone", TestStatus.PASSED, null)),
            store.compare(a.id, b.id),
        )
    }

    @Test fun `tests that were not chosen are not reported as gone`() {
        val a = finished("broke" to TestStatus.FAILED, "other" to TestStatus.PASSED)
        val b = finished("broke" to TestStatus.PASSED, request = request(selection = Selection.Names(listOf("broke"))))
        assertEquals(listOf(ResultChange("broke", TestStatus.FAILED, TestStatus.PASSED)), store.compare(a.id, b.id))
    }

    private fun on(sha: String, vararg results: Pair<String, TestStatus>, environment: String = "local") {
        val run = store.create(request().copy(environment = environment))
        store.update(run.copy(status = RunStatus.FAILED, refs = run.refs.map { it.copy(sha = sha) }, finishedAt = now))
        store.saveResults(run.id, results.map { result(it.first, it.second) })
    }

    @Test fun `flaky means both results on the same commits`() {
        val f = TestStatus.FAILED; val p = TestStatus.PASSED
        on("s1", "chance" to p, "broken" to p); on("s2", "chance" to p, "broken" to f)
        on("s1", "chance" to f, "broken" to p); on("s1", "chance" to TestStatus.SKIPPED, "broken" to p)
        on("s1", "broken" to f, environment = "staging")
        assertEquals(listOf(FlakyTest("chance", failures = 1, runs = 2)), store.flaky(1))
    }

    @Test fun `history gives the outcomes of the last runs`() {
        finished("a" to TestStatus.PASSED); store.create(request()); finished("a" to TestStatus.FAILED, "b" to TestStatus.PASSED); finished("a" to TestStatus.PASSED)
        val history = store.history(1, "e2e", 2)
        assertEquals(listOf(4L, 3L), history.map { it.first.id })
        assertEquals(listOf("a" to TestStatus.FAILED, "b" to TestStatus.PASSED), history.last().second.map { it.name to it.status })
    }

    @Test fun `evidence survives`() {
        val run = finished("a" to TestStatus.FAILED)
        val evidence = mapOf("a" to dev.runner.evidence.Evidence(browser = "Chrome 1", steps = listOf(dev.runner.evidence.Step("Open /", 1.0))))
        store.saveEvidence(run.id, evidence)
        assertEquals(evidence, store.evidence(run.id))
    }

    @Test fun `projects remember approved commands`() {
        val projects = ProjectStore(db)
        val added = projects.add(home.resolve("runner.yaml"), "Demo")
        assertEquals(added, projects.add(home.resolve("runner.yaml"), "Demo"))
        assertNull(projects.approvedCommands(added.id))
        projects.approve(added.id, "h1")
        assertEquals("h1", projects.approvedCommands(added.id))
        assertEquals(listOf(added), projects.list())
    }
}
