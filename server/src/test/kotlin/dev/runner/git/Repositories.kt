package dev.runner.git

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createParentDirectories
import kotlin.io.path.writeText

/** A local git repository to run against. */
class TestRepository(val dir: Path) {
    init { dir.createDirectories(); git("init", "-q", "-b", "main") }
    val url get() = dir.toString()

    fun commit(vararg files: Pair<String, String>): String {
        for ((path, text) in files) dir.resolve(path).createParentDirectories().writeText(text)
        git("add", "-A")
        git("-c", "user.name=Demo", "-c", "user.email=demo@example.com", "commit", "-q", "--allow-empty", "-m", "Change")
        return git("rev-parse", "HEAD").trim()
    }
    fun branch(name: String) { git("checkout", "-q", "-B", name) }

    fun git(vararg args: String): String {
        val process = ProcessBuilder("git", *args).directory(dir.toFile()).redirectErrorStream(true).start()
        val output = process.inputStream.readBytes().decodeToString()
        check(process.waitFor() == 0) { output }
        return output
    }
}
