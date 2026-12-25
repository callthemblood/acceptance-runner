package dev.runner.env

import dev.runner.config.EnvironmentConfig
import dev.runner.process.CommandSpec
import dev.runner.process.ProcessRunner
import dev.runner.process.RunningProcess
import dev.runner.process.SecretMask
import dev.runner.process.awaitOrStop
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

class EnvironmentException(message: String) : Exception(message)

interface StartedEnvironment {
    /** Never fails: what goes wrong is written to the log. */
    suspend fun stop()
}

class EnvironmentManager(private val processes: ProcessRunner, private val http: ReadinessProbe) {
    /** Returns when the application is ready. If that fails or is cancelled, everything started is stopped first. */
    suspend fun start(
        runId: Long, env: EnvironmentConfig, dir: Path, variables: Map<String, String>, mask: SecretMask, onLine: (String) -> Unit,
    ): StartedEnvironment {
        val command = env.start ?: return object : StartedEnvironment { override suspend fun stop() = Unit }
        val shell = Shell(runId, dir, variables, mask, onLine)
        checkSeparate(env, shell)
        env.ready?.let { if (http.status(it) != null) throw EnvironmentException("Something already answers at $it. Stop it and run again.") }

        val started = Started(env, shell)
        try {
            val process = shell.start(command).also { started.process = it }
            awaitReady(env, process)
        } catch (e: Throwable) {
            started.stop()
            throw e
        }
        return started
    }

    /** Stops what an earlier Runner left behind when it was closed during a run. */
    suspend fun cleanUp(runId: Long, env: EnvironmentConfig, dir: Path, variables: Map<String, String>) {
        val command = stopCommand(env) ?: return
        if (!ComposeGuard.setsProjectName(command)) Shell(runId, dir, variables, SecretMask(emptyList())) {}.finish(command, STOP_LIMIT)
    }

    /** Containers must not outlive the run, even when the project has no stop command. */
    private fun stopCommand(env: EnvironmentConfig): String? =
        env.stop ?: env.start?.let(ComposeGuard::options)?.let { "docker compose $it down -v".replace("  ", " ") }

    private suspend fun checkSeparate(env: EnvironmentConfig, shell: Shell) {
        if (listOfNotNull(env.start, env.stop).any(ComposeGuard::setsProjectName)) {
            throw EnvironmentException("The environment sets a Compose project name. Remove it, so that Runner can keep its containers apart from yours.")
        }
        val options = ComposeGuard.options(env.start!!) ?: return
        val config = CopyOnWriteArrayList<String>()
        // When this fails, the start command fails too and says why.
        if (shell.finish("docker compose $options config --format json".replace("  ", " "), 1.minutes) { config += it } != 0) return
        val shared = ComposeGuard.sharedVolumes(config, shell.project)
        if (shared.isNotEmpty()) {
            throw EnvironmentException("The Compose file gives a fixed name to volume ${shared.joinToString()}, so a run would use and delete your own data. Remove \"name\" from it.")
        }
    }

    private suspend fun awaitReady(env: EnvironmentConfig, process: RunningProcess) {
        val inTime = withTimeoutOrNull(env.timeout) {
            if (env.ready == null) checkCode(process.await())
            else while (true) {
                if (!process.isAlive) checkCode(process.await())
                if (http.status(env.ready) in 200..299) break
                delay(300.milliseconds)
            }
            true
        }
        if (inTime == null) throw EnvironmentException(
            if (env.ready == null) "The start command did not finish within ${env.timeout}. If it keeps running, set an address in \"ready\"."
            else "The application did not respond within ${env.timeout}.",
        )
    }

    private fun checkCode(code: Int) { if (code != 0) throw EnvironmentException("The start command ended with code $code.") }

    private inner class Shell(runId: Long, private val dir: Path, variables: Map<String, String>, private val mask: SecretMask, private val onLine: (String) -> Unit) {
        val project = "runner-$runId"
        private val variables = variables + ("COMPOSE_PROJECT_NAME" to project)

        fun log(line: String) = onLine(line)
        fun start(command: String, onLine: (String) -> Unit = this.onLine) = processes.start(CommandSpec(command, dir, variables), mask, onLine)
        /** The exit code, or null when it took too long. */
        suspend fun finish(command: String, limit: Duration, onLine: (String) -> Unit = this.onLine): Int? =
            withTimeoutOrNull(limit) { start(command, onLine).awaitOrStop() }
    }

    private inner class Started(private val env: EnvironmentConfig, private val shell: Shell) : StartedEnvironment {
        var process: RunningProcess? = null

        override suspend fun stop() = withContext(NonCancellable + Dispatchers.IO) {
            try {
                ComposeGuard.options(env.start!!)?.let { shell.finish("docker compose $it logs --no-color --tail 2000".replace("  ", " "), 1.minutes) }
                stopCommand(env)?.let { command ->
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
