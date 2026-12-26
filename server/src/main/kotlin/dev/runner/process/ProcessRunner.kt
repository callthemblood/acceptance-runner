package dev.runner.process

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** [command] is a line for the shell. */
data class CommandSpec(val command: String, val dir: Path, val env: Map<String, String> = emptyMap())

interface RunningProcess {
    val isAlive: Boolean
    /** Waits for the end and for the output that is already written. Returns the exit code. */
    suspend fun await(): Int
    /** Ends the whole process tree: asks first, and kills what is left after a while. Returns at once. */
    fun stop()
}

/** Waits for the end. When the coroutine is cancelled, stops the process and waits until it is gone. */
suspend fun RunningProcess.awaitOrStop(): Int = try {
    await()
} catch (e: CancellationException) {
    stop()
    withContext(NonCancellable) { await() }
    throw e
}

class ProcessRunner(private val grace: Duration = 10.seconds) {
    private val running = ConcurrentHashMap.newKeySet<Started>()

    fun start(spec: CommandSpec, mask: SecretMask, onLine: (String) -> Unit): RunningProcess =
        start(listOf("/bin/sh", "-c", spec.command), spec.dir, spec.env, mask, onLine)

    /** Starts a program without a shell, so nothing in [args] can be read as a command. */
    fun start(args: List<String>, dir: Path, env: Map<String, String>, mask: SecretMask, onLine: (String) -> Unit): RunningProcess {
        val builder = ProcessBuilder(args).directory(dir.toFile()).redirectErrorStream(true).redirectInput(File("/dev/null"))
        builder.environment().putAll(env)
        val process = Started(builder.start()) { onLine(mask.apply(it.replace(ANSI, ""))) }
        running += process
        process.ended.whenComplete { _, _ -> running -= process }
        return process
    }

    /** For when Runner itself is closing. */
    fun stopAll() = running.forEach { it.stop() }

    private inner class Started(private val process: Process, onLine: (String) -> Unit) : RunningProcess {
        private val victims = ConcurrentHashMap.newKeySet<ProcessHandle>()
        private val reader = thread(isDaemon = true, name = "output of ${process.pid()}") {
            try { process.inputStream.bufferedReader().useLines { lines -> lines.forEach(onLine) } } catch (_: java.io.IOException) { /* closed */ }
        }
        val ended: CompletableFuture<Int> = process.onExit().thenApplyAsync {
            // A child left in the background keeps the output open, so do not wait for its end.
            reader.join(OUTPUT_WAIT_MS)
            it.exitValue()
        }

        override val isAlive get() = process.isAlive

        override suspend fun await(): Int {
            val code = ended.await()
            withContext(NonCancellable) { victims.forEach { it.onExit().await() } }
            return code
        }

        override fun stop() {
            val tree = process.descendants().toList() + process.toHandle()
            victims += tree
            tree.forEach { it.destroy() }
            CompletableFuture.delayedExecutor(grace.inWholeMilliseconds, TimeUnit.MILLISECONDS).execute {
                val left = victims.filter { it.isAlive }
                (left.flatMap { it.descendants().toList() } + left).forEach { it.destroyForcibly() }
            }
        }
    }

    private companion object {
        const val OUTPUT_WAIT_MS = 2000L
        val ANSI = Regex("\u001B\\[[0-9;?]*[ -/]*[@-~]")
    }
}
