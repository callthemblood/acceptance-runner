package dev.runner.env

import dev.runner.process.ProcessRunner
import dev.runner.process.SecretMask
import dev.runner.process.awaitOrStop
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.isExecutable
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * Keeps the containers, volumes and images of one run apart from everything else on this computer.
 * A command can start Compose in many ways (a script, make, another folder), so the check stands in front of `docker` itself.
 */
class ComposeProject(runId: Long, private val folder: Path, private val processes: ProcessRunner) {
    val name = "runner-$runId"

    /** [base] with the project's name and with the checked `docker` first in PATH. */
    fun variables(base: Map<String, String>): Map<String, String> {
        val path = base["PATH"] ?: System.getenv("PATH").orEmpty()
        val bin = folder.resolve("bin").createDirectories()
        for (program in listOf("docker", "docker-compose")) {
            val real = find(program, path) ?: continue
            val standalone = if (program == "docker") "no" else "yes"
            val head = listOf("real" to real.toString(), "standalone" to standalone, "project" to name, "folder" to folder.toString())
            val guard = bin.resolve(program)
            guard.writeText("#!/bin/sh\n" + head.joinToString("") { (key, value) -> "$key='${value.replace("'", "'\\''")}'\n" } + "set -- '$WITH_VALUE' \"\$@\"\n" + GUARD)
            guard.toFile().setExecutable(true)
        }
        return base + mapOf("PATH" to "$bin:$path", "COMPOSE_PROJECT_NAME" to name)
    }

    /** Why a Compose call was not let through, if there was one. */
    fun refusal(): String? = folder.resolve("refused").takeIf { it.exists() }?.readText()?.trim()

    /** The last lines that the containers wrote. */
    suspend fun logs(variables: Map<String, String>, onLine: (String) -> Unit) = compose(variables, 1.minutes, onLine, "logs", "--no-color", "--tail", "2000")

    /** Removes all that Compose made for the run, whatever the project's own stop command does. */
    suspend fun tearDown(variables: Map<String, String>, onLine: (String) -> Unit) =
        compose(variables, 5.minutes, onLine, "down", "-v", "--remove-orphans", "--rmi", "local")

    private suspend fun compose(variables: Map<String, String>, limit: Duration, onLine: (String) -> Unit, vararg args: String) {
        if (!folder.resolve("used").exists()) return
        val path = variables["PATH"].orEmpty()
        val program = find("docker", path)?.let { listOf(it.toString(), "compose") } ?: find("docker-compose", path)?.let { listOf(it.toString()) } ?: return
        try {
            val code = withTimeoutOrNull(limit) {
                processes.start(program + listOf("-p", name) + args, folder, variables + ("COMPOSE_PROJECT_NAME" to name), SecretMask(emptyList()), onLine).awaitOrStop()
            }
            if (code != 0) onLine("docker compose ${args.first()} did not succeed for $name.")
        } catch (e: IOException) {
            onLine("Docker could not be started: ${e.message}")
        }
    }

    /** The program itself, not the guard. */
    private fun find(program: String, path: String): Path? = path.split(':').filter { it.startsWith("/") && Path.of(it) != folder.resolve("bin") }
        .map { Path.of(it, program) }.firstOrNull { it.isRegularFile() && it.isExecutable() }

    private companion object {
        const val WITH_VALUE = "-f --file --profile --env-file --project-directory -p --project-name --parallel --ansi --progress"
        val GUARD = ComposeProject::class.java.getResource("/docker-guard.sh")!!.readText()
    }
}
