package dev.runner.check

import dev.runner.api.publishedPort
import dev.runner.config.ConfigParser
import dev.runner.config.ParseResult
import dev.runner.git.GitClient
import dev.runner.git.TestRepository
import dev.runner.mobile.Appium
import dev.runner.mobile.Devices
import dev.runner.mobile.Tools
import dev.runner.process.ProcessRunner
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class DoctorTest {
    @TempDir lateinit var temp: Path
    private val repo by lazy { TestRepository(temp.resolve("my shop")).apply { commit("e2e/T.kt" to "class T", "e2e/package.json" to "{}") } }

    private fun check(folder: String, rest: String = ""): Map<String, Check> = runBlocking {
        val bin = temp.resolve("bin").createDirectories()
        for (name in listOf("npm", "node")) bin.resolve(name).apply { writeText("#!/bin/sh\necho 22.0.0\n"); toFile().setExecutable(true) }
        val text = "project: P\nrepos:\n  r: { url: \"${repo.url}\", branch: main }\nfolders:\n  e2e: { repo: r, path: e2e, use: tests, $folder }\n$rest"
        val config = assertIs<ParseResult.Ok>(ConfigParser.parse(text), "${ConfigParser.parse(text)}").config
        val processes = ProcessRunner(); val tools = Tools(processes, mapOf("PATH" to "$bin:/usr/bin:/bin"), temp)
        Doctor(GitClient(temp.resolve("home"), processes), tools, Devices(tools), Appium(temp.resolve("home"), tools, processes)).check(config, temp).associateBy { it.name }
    }

    @Test fun `words of the shell and quoted text are no programs`() {
        val found = check("framework: selenium, install: 'if [ ! -d x ]; then npm ci; fi', run: '(cd . && npm test) --grep \"cart|login\" | special-tool {filter}'")
        assertEquals(listOf("node", "npm", "special-tool"), found.values.filter { it.group == "This computer" && it.name != "Chrome" }.map { it.name }.sorted())
        assertEquals(CheckStatus.WARN, found.getValue("special-tool").status)
        assertEquals(CheckStatus.WARN, found.getValue("Result files of e2e").status)
    }

    @Test fun `what would break a run is said`() {
        val found = check("framework: playwright, install: npm ci, run: npx playwright test", "environments: { staging: { url: 'http://127.0.0.1:1' } }")
        assertEquals(CheckStatus.FAIL, found.getValue("Install command of e2e").status)
        assertEquals(CheckStatus.WARN, found.getValue("Address for the tests").status)
        assertEquals(CheckStatus.WARN, found.getValue("Environment staging").status)
    }

    @Test fun `an own appium server is asked instead of looking for the program`() {
        temp.resolve("mine.env").writeText("APPIUM_URL=http://127.0.0.1:1\n")
        assertEquals("Nothing answers at http://127.0.0.1:1.", check("framework: appium, env_file: mine.env, run: 'npm test {filter}'").getValue("Appium").text)
    }

    @Test fun `the port of the application in a compose file`() {
        assertEquals(8180, publishedPort("services:\n  db:\n    ports:\n      - \"5432:5432\"\n  app:\n    ports:\n      - \"127.0.0.1:8180:80\"\n"))
        assertEquals(null, publishedPort("services: {}"))
    }
}
