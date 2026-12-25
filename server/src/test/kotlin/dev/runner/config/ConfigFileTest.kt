package dev.runner.config

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals

class ConfigFileTest {
    @TempDir lateinit var dir: Path
    private val good = "project: Demo # mine\nrepos: {}\nfolders: {}\n"
    private val path get() = dir.resolve("runner.yaml")

    @Test fun `saves over the version that was opened`() {
        path.writeText(good)
        val file = ConfigFile(path)
        val saved = file.save(good.replace("Demo", "New"), file.read().hash)
        assertEquals("project: New # mine\nrepos: {}\nfolders: {}\n", path.readText())
        assertEquals(saved.hash, file.read().hash)
        assertEquals(listOf("runner.yaml"), dir.listDirectoryEntries().map { it.name })
    }

    @Test fun `a change made by hand is not overwritten`() {
        path.writeText(good)
        val opened = ConfigFile(path).read()
        path.writeText(good + "# by hand\n")
        val e = assertFailsWith<ConfigChanged> { ConfigFile(path).save(good, opened.hash) }
        assertEquals(good + "# by hand\n", e.current.text)
        assertEquals(good + "# by hand\n", path.readText())
    }

    @Test fun `a wrong file is not saved`() {
        path.writeText(good)
        val e = assertFailsWith<InvalidConfig> { ConfigFile(path).save(good + "oops: 1\n", ConfigFile(path).read().hash) }
        assertEquals(4, e.errors.single().line)
        assertEquals(good, path.readText())
    }

    @Test fun `a linked file is changed in its own place`() {
        val real = dir.resolve("real.yaml").also { it.writeText(good) }
        Files.createSymbolicLink(path, real)
        ConfigFile(path).save(good + "# x\n", ConfigFile(path).read().hash)
        assertEquals(good + "# x\n", real.readText())
        assertEquals(true, Files.isSymbolicLink(path))
    }

    @Test fun `hash of commands changes with any command`() {
        fun config(run: String = "npm test", start: String = "up", timeout: String = "1m") = assertIs<ParseResult.Ok>(ConfigParser.parse(
            "project: P\nrepos: { r: { url: u, branch: b } }\nfolders: { t: { repo: r, use: tests, framework: selenium, run: $run } }\nenvironments: { e: { start: $start, timeout: $timeout } }",
        )).config
        assertEquals(listOf("npm test", "up"), config().commands())
        assertEquals(config().commandsHash(), config(timeout = "2m").commandsHash())
        assertNotEquals(config().commandsHash(), config(run = "rm -rf x").commandsHash())
        assertNotEquals(config().commandsHash(), config(start = "down").commandsHash())
    }
}
