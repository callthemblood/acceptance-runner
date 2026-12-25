package dev.runner.store

import dev.runner.run.LabeledResult
import dev.runner.run.RunRequest
import dev.runner.run.RunStatus
import dev.runner.tests.Selection
import dev.runner.tests.TestResult
import dev.runner.tests.TestStatus
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Duration
import java.time.Instant
import kotlin.io.path.createParentDirectories
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.setLastModifiedTime
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals

class RetentionTest {
    @TempDir lateinit var home: Path

    @Test fun `old files go, results and active runs stay`() {
        var now = Instant.parse("2026-01-01T00:00:00Z")
        val db = Database(home.resolve("runner.db"))
        val store = RunStore(db) { now }
        fun run(status: RunStatus): Long {
            val run = store.create(RunRequest(1, mapOf("e2e" to "main"), "e2e", null, Selection.All))
            store.update(run.copy(status = status, finishedAt = now.takeIf { status == RunStatus.PASSED }))
            store.saveResults(run.id, listOf(LabeledResult(TestResult("a", TestStatus.PASSED, 1.0, attachments = listOf("0/a.png")), null)))
            for (folder in listOf("runs", "work")) home.resolve("$folder/${run.id}/x").createParentDirectories().writeText("x")
            return run.id
        }
        val old = run(RunStatus.PASSED); val active = run(RunStatus.RUNNING)
        now += Duration.ofDays(31)
        val fresh = run(RunStatus.PASSED)

        Retention(home, store) { now }.clean()

        fun kept(folder: String) = listOf(old, active, fresh).filter { home.resolve("$folder/$it").exists() }
        assertEquals(listOf(active, fresh), kept("runs"))
        assertEquals(listOf(active), kept("work"))
        assertEquals(emptyList(), store.results(old).single().result.attachments)
        assertEquals(listOf("0/a.png"), store.results(fresh).single().result.attachments)
        db.close()
    }

    @Test fun `folders left by a crash go after a day`() {
        val db = Database(home.resolve("runner.db"))
        val (old, fresh) = listOf("work/scan-1", "mirrors/new-2").map { home.resolve(it).createDirectories() }
        old.setLastModifiedTime(FileTime.from(Instant.now() - Duration.ofDays(2)))
        Retention(home, RunStore(db)).clean()
        assertEquals(listOf(false, true), listOf(old.exists(), fresh.exists()))
        db.close()
    }
}
