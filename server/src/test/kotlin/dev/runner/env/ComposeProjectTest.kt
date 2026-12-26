package dev.runner.env

import dev.runner.process.CommandSpec
import dev.runner.process.ProcessRunner
import dev.runner.process.SecretMask
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readLines
import kotlin.io.path.writeText
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

@Timeout(60)
class ComposeProjectTest {
    @TempDir lateinit var dir: Path
    private lateinit var project: ComposeProject
    private lateinit var variables: Map<String, String>
    private val lines = CopyOnWriteArrayList<String>()
    private val processes = ProcessRunner()
    private val calls get() = dir.resolve("calls").takeIf { it.exists() }?.readLines().orEmpty()
    /** Calls other than the check that Runner makes itself. */
    private val real get() = calls.filter { "config --format json" !in it }

    private val own = """{ "name": "runner-42", "volumes": { "db": { "name": "runner-42_db" }, "shared": { "name": "cache", "external": true } } }"""
    private val fixed = """{ "name": "runner-42", "volumes": { "own": { "name": "runner-42_own" }, "db": { "name": "shop-data" } } }"""

    /** A `docker` that writes down every call and answers `config` with what Compose would print. */
    @BeforeTest fun prepare() {
        val bin = dir.resolve("real bin").createDirectories()
        for (name in listOf("docker", "docker-compose")) bin.resolve(name).also {
            it.writeText("#!/bin/sh\nprintf '%s' \"$name \$COMPOSE_PROJECT_NAME:\" >> '$dir/calls'; for a in \"\$@\"; do printf ' %s' \"\$a\" >> '$dir/calls'; done; echo >> '$dir/calls'\ncase \"\$*\" in *'config --format json') cat '$dir/config.json';; *logs*) echo 'api | hello';; esac\n")
        }.toFile().setExecutable(true)
        project = ComposeProject(42, dir.resolve("tools"), processes)
        variables = project.variables(mapOf("PATH" to "$bin:${System.getenv("PATH")}", "COMPOSE_PROJECT_NAME" to "mine"))
        config(own)
    }
    /** Compose prints with two spaces for each level. */
    private fun config(json: String) = dir.resolve("config.json").writeText(
        PRETTY.encodeToString(PRETTY.parseToJsonElement(json)) + "\n",
    )
    private fun run(command: String): Int = runBlocking { processes.start(CommandSpec(command, dir, variables), SecretMask(emptyList())) { lines += it }.await() }

    @Test fun `every command gets a project of its own`() {
        assertEquals(0, run("docker compose -f 'my file.yaml' up -d"))
        assertEquals(listOf("docker runner-42: compose -f my file.yaml up -d"), real)
        assertNull(project.refusal())
    }

    @Test fun `a volume with a fixed name is refused however Compose is started`() {
        config(fixed)
        dir.resolve("deploy").createDirectories()
        dir.resolve("start.sh").writeText("docker compose up -d\n")
        for (command in listOf(
            "docker compose up -d", "docker compose build && docker compose up -d", "cd deploy && docker compose -f x.yaml --profile dev up -d", "sh start.sh",
            "docker-compose up", "docker --context default compose run api migrate", "docker compose down -v",
        )) {
            assertNotEquals(0, run(command), command)
            assertContains(project.refusal()!!, "shop-data")
        }
        assertEquals(listOf("docker runner-42: compose build"), real)
        assertContains(lines.joinToString("\n"), "shop-data")
    }

    @Test fun `another project name is refused`() {
        for (command in listOf(
            "docker compose -p shop down -v", "docker compose -pshop up", "docker compose --project-name shop up", "docker-compose --project-name=shop up",
            "COMPOSE_PROJECT_NAME=shop docker compose up", "env -u COMPOSE_PROJECT_NAME docker compose up",
        )) {
            assertNotEquals(0, run(command), command)
            assertContains(project.refusal()!!, "project name", message = command)
        }
        assertEquals(emptyList(), calls)
        assertEquals(0, run("docker compose -p runner-42 ps"))
    }

    @Test fun `other docker commands are left alone`() {
        for (command in listOf("docker ps", "docker run -p 80:80 image compose up", "docker compose version")) assertEquals(0, run(command))
        assertEquals(listOf("docker runner-42: ps", "docker runner-42: run -p 80:80 image compose up", "docker runner-42: compose version"), real)
    }

    @Test fun `everything of the project is taken down, if there was any`() = runBlocking {
        project.tearDown(variables) { lines += it }
        assertEquals(emptyList(), calls)
        run("docker compose up -d")
        project.logs(variables) { lines += it }
        project.tearDown(variables) { lines += it }
        assertEquals(listOf("logs --no-color --tail 2000", "down -v --remove-orphans --rmi local").map { "docker runner-42: compose -p runner-42 $it" }, real.drop(1))
        assertContains(lines, "api | hello")
    }

    @Test fun `works without docker`() = runBlocking {
        val none = ComposeProject(1, dir.resolve("none"), processes)
        assertEquals("/nothing", none.variables(mapOf("PATH" to "/nothing"))["PATH"]!!.substringAfter(':'))
        none.tearDown(mapOf("PATH" to "/nothing")) {}
    }

    private companion object {
        @OptIn(ExperimentalSerializationApi::class) val PRETTY = Json { prettyPrint = true; prettyPrintIndent = "  " }
    }
}
