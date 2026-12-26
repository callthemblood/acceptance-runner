package dev.runner.env

import dev.runner.config.EnvironmentConfig
import dev.runner.process.CommandSpec
import dev.runner.process.ProcessRunner
import dev.runner.process.RunningProcess
import dev.runner.process.SecretMask
import dev.runner.process.awaitOrStop
import dev.runner.tests.ErrorLine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

class EnvironmentException(message: String) : Exception(message)

interface StartedEnvironment {
    /** Never fails: what goes wrong is written to the log. */
    suspend fun stop()
}

class EnvironmentManager(private val processes: ProcessRunner, private val http: ReadinessProbe) {
    /** [compose] is null for everything but the last thing that is started: the containers of a run are one project, and their logs are read once. Returns when the application is ready. If that fails or is cancelled, everything started is stopped first. */
    suspend fun start(
        compose: ComposeProject?, env: EnvironmentConfig, dir: Path, variables: Map<String, String>, mask: SecretMask, onLine: (String) -> Unit,
    ): StartedEnvironment {
        val command = env.start ?: return object : StartedEnvironment { override suspend fun stop() = Unit }
        val error = ErrorLine()
        val said = AtomicBoolean(env.readyText == null)
        val shell = Shell(dir, variables, mask) { line -> error.read(line); if (env.readyText != null && env.readyText in line) said.set(true); onLine(line) }
        env.ready.forEach { if (http.status(it) != null) throw EnvironmentException("Something already answers at $it. Stop it and run again.") }

        val started = Started(env, shell, compose)
        try {
            val process = shell.start(command).also { started.process = it }
            awaitReady(env, process, said::get, error)
        } catch (e: Throwable) {
            started.stop()
            throw e
        }
        return started
    }

    /** Runs the stop command for an earlier Runner that was closed during a run. */
    suspend fun cleanUp(env: EnvironmentConfig, dir: Path, variables: Map<String, String>) {
        if (env.start != null && env.stop != null) Shell(dir, variables, SecretMask(emptyList())) {}.finish(env.stop, STOP_LIMIT)
    }

    private suspend fun awaitReady(env: EnvironmentConfig, process: RunningProcess, said: () -> Boolean, error: ErrorLine) {
        val waiting = env.ready.toMutableList()
        val inTime = withTimeoutOrNull(env.timeout) {
            if (env.ready.isEmpty() && env.readyText == null) checkCode(process.await(), error)
            else while (true) {
                if (!process.isAlive) checkCode(process.await(), error)
                for (url in waiting.toList()) http.status(url)?.let { if (if (env.readyStatus == null) it in 200..299 else url.startsWith("tcp:") || it == env.readyStatus) waiting -= url }
                if (waiting.isEmpty() && said()) break
                delay(300.milliseconds)
            }
            true
        }
        if (inTime == null) throw EnvironmentException(
            when {
                env.ready.isEmpty() && env.readyText == null -> "The start command did not finish within ${env.timeout}. If it keeps running, set an address in \"ready\"."
                waiting.isEmpty() -> "\"${env.readyText}\" did not appear in the output within ${env.timeout}."
                env.ready.size == 1 -> "The application did not respond within ${env.timeout}."
                else -> "${waiting.joinToString()} did not respond within ${env.timeout}."
            },
        )
    }

    private fun checkCode(code: Int, error: ErrorLine) { if (code != 0) throw EnvironmentException("The start command ended with code $code." + error.text?.let { " $it" }.orEmpty()) }

    private inner class Shell(private val dir: Path, val variables: Map<String, String>, private val mask: SecretMask, private val onLine: (String) -> Unit) {
        fun log(line: String) = onLine(line)
        fun start(command: String) = processes.start(CommandSpec(command, dir, variables), mask, onLine)
        /** The exit code, or null when it took too long. */
        suspend fun finish(command: String, limit: Duration): Int? = withTimeoutOrNull(limit) { start(command).awaitOrStop() }
    }

    private inner class Started(private val env: EnvironmentConfig, private val shell: Shell, private val compose: ComposeProject?) : StartedEnvironment {
        var process: RunningProcess? = null

        override suspend fun stop() = withContext(NonCancellable + Dispatchers.IO) {
            try {
                compose?.logs(shell.variables, shell::log)
                env.stop?.let { command ->
                    val code = shell.finish(command, STOP_LIMIT)
                    if (code != 0) shell.log(if (code == null) "The stop command did not finish within $STOP_LIMIT." else "The stop command ended with code $code.")
                }
            } catch (e: java.io.IOException) {
                shell.log("The environment could not be stopped: ${e.message}")
            }
            process?.takeIf { it.isAlive }?.let { it.stop(); it.await() }
            Unit
        }
    }

    private companion object { val STOP_LIMIT = 5.minutes }
}
