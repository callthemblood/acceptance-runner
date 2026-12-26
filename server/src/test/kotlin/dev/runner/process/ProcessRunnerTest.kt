package dev.runner.process

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

@Timeout(40)
class ProcessRunnerTest {
    @TempDir lateinit var dir: Path
    private val lines = CopyOnWriteArrayList<String>()
    private val processes = ProcessRunner()

    private fun start(command: String, env: Map<String, String> = emptyMap(), mask: SecretMask = SecretMask(emptyList())) =
        processes.start(CommandSpec(command, dir, env), mask) { lines += it }

    @Test fun `lines arrive in order and the exit code is returned`() = runBlocking {
        assertEquals(3, start("echo one; echo two >&2; echo three; exit 3").await())
        assertEquals(listOf("one", "two", "three"), lines)
    }

    @Test fun `runs in the folder with the given variables`() = runBlocking {
        start("pwd; echo \$NAME", mapOf("NAME" to "a b")).await()
        assertEquals(listOf(dir.toRealPath().toString(), "a b"), lines)
    }

    @Test fun `stop ends child processes too`() = runBlocking {
        val process = start("sh -c 'echo \$\$ > pid; exec sleep 60' & wait")
        val pid = childPid()
        assertTrue(process.also { it.stop() }.await() != 0)
        assertFalse(isAlive(pid))
    }

    @Test fun `a process that ignores stop is killed`() = runBlocking {
        val process = ProcessRunner(grace = 1.seconds).start(CommandSpec("trap '' TERM; echo \$\$ > pid; while true; do sleep 1; done", dir), SecretMask(emptyList())) {}
        val pid = childPid()
        process.stop()
        assertNotEquals(0, process.await())
        assertFalse(isAlive(pid))
    }

    @Test fun `a background child does not hold the command open`() = runBlocking {
        val time = measureTime { assertEquals(0, start("echo up; sleep 30 &").await()) }
        assertTrue(time < 15.seconds, "$time")
        assertEquals(listOf("up"), lines)
    }

    @Test fun `secrets are masked`() = runBlocking {
        start("echo token=s3cret-value and abc", mask = SecretMask(listOf("s3cret", "s3cret-value", "abc"))).await()
        assertEquals(listOf("token=*** and abc"), lines)
    }

    private suspend fun childPid(): Long {
        val file = dir.resolve("pid")
        while (!file.exists() || file.readText().isBlank()) delay(20)
        return file.readText().trim().toLong()
    }
    private fun isAlive(pid: Long) = ProcessHandle.of(pid).map { it.isAlive }.orElse(false)
}
