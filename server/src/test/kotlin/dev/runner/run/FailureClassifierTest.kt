package dev.runner.run

import dev.runner.config.FlakyMark
import dev.runner.config.KnownFailure
import dev.runner.config.ProjectConfig
import dev.runner.store.Database
import dev.runner.store.RunStore
import dev.runner.tests.Selection
import dev.runner.tests.TestResult
import dev.runner.tests.TestStatus
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

class FailureClassifierTest {
    @TempDir lateinit var home: Path
    private lateinit var db: Database
    private lateinit var store: RunStore

    @BeforeTest fun open() { db = Database(home.resolve("runner.db")); store = RunStore(db) }
    @AfterTest fun close() = db.close()

    private fun run(sha: String, environment: String? = "local") = store.create(RunRequest(1, mapOf("e2e" to "main"), "e2e", environment, Selection.All))
        .copy(refs = listOf(FolderRef("e2e", "main", sha))).also(store::update)
    private fun failure(cause: String = "Timeout after 5 s") = TestResult("A.x", TestStatus.FAILED, 1.0, cause)
    private fun label(run: Run, result: TestResult, vararg known: KnownFailure) = FailureClassifier(store).label(run, ProjectConfig("P", emptyMap(), emptyMap(), knownFailures = known.toList(), flakyTests = flaky), listOf(result), sameApplication = true).single().label
    private var flaky = emptyList<FlakyMark>()
    private fun passedOn(sha: String, environment: String? = "local") = store.saveResults(run(sha, environment).id, listOf(LabeledResult(TestResult("A.x", TestStatus.PASSED, 1.0), null)))

    @Test fun `known when the test and the start of the cause match`() =
        assertEquals(FailureLabel.KNOWN, label(run("s1"), failure(), KnownFailure("A.x", "Timeout")))

    @Test fun `new when the cause is different`() =
        assertEquals(FailureLabel.NEW, label(run("s1"), failure("Wrong total"), KnownFailure("A.x", "Timeout"), KnownFailure("B.y", "Wrong")))

    @Test fun `flaky when it passed on the same commits`() { passedOn("s1"); assertEquals(FailureLabel.FLAKY, label(run("s1"), failure())) }

    @Test fun `new when it passed on other commits`() { passedOn("s0"); assertEquals(FailureLabel.NEW, label(run("s1"), failure())) }

    @Test fun `new when it passed in another environment`() { passedOn("s1", "staging"); assertEquals(FailureLabel.NEW, label(run("s1"), failure())) }

    @Test fun `passed tests have no label`() = assertEquals(null, label(run("s1"), TestResult("A.x", TestStatus.PASSED, 1.0)))

    @Test fun `a mark without a playwright project is for all of them`() {
        val config = ProjectConfig("P", emptyMap(), emptyMap(), flakyTests = listOf(FlakyMark("a.spec.ts › x"), FlakyMark("[phone] › a.spec.ts › y")))
        fun label(name: String) = FailureClassifier(store).label(run("s9"), config, listOf(TestResult(name, TestStatus.FAILED, 1.0, "Boom")), sameApplication = true).single().label
        assertEquals(listOf(FailureLabel.FLAKY, FailureLabel.FLAKY, FailureLabel.NEW, FailureLabel.FLAKY), listOf("[phone] › a.spec.ts › x", "a.spec.ts › x", "[desktop] › a.spec.ts › y", "[phone] › a.spec.ts › y").map(::label))
    }

    @Test fun `marked by hand`() {
        flaky = listOf(FlakyMark("A.x"))
        assertEquals(FailureLabel.FLAKY, label(run("s1"), failure()))
        assertEquals(FailureLabel.KNOWN, label(run("s1"), failure(), KnownFailure("A.x")))
    }
}
