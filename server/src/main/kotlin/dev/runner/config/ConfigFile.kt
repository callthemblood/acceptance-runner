package dev.runner.config

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

class ConfigChanged(val current: ConfigText) : Exception("The file changed on disk.")
class InvalidConfig(val errors: List<ConfigError>) :
    Exception("runner.yaml has an error. " + errors.first().let { (line, _, message) -> if (line == null) message else "Line $line: $message" })

class ConfigText(val text: String) {
    val hash: String = sha256(text)
    val parsed: ParseResult by lazy { ConfigParser.parse(text) }
    val errors: List<ConfigError> get() = (parsed as? ParseResult.Invalid)?.errors.orEmpty()
    fun valid(): ProjectConfig = when (val result = parsed) {
        is ParseResult.Ok -> result.config
        is ParseResult.Invalid -> throw InvalidConfig(result.errors)
    }
}

/** A project's runner.yaml, which the user also edits by hand. */
class ConfigFile(private val path: Path) {
    fun read() = ConfigText(path.readText())

    /** Saves only a correct [text], and only over the version with [baseHash]. */
    fun save(text: String, baseHash: String): ConfigText = synchronized(LOCK) {
        val next = ConfigText(text)
        val current = read()
        if (current.hash != baseHash) throw ConfigChanged(current)
        next.valid()
        // A crash in the middle must not leave half a file. A link stays a link.
        val real = path.toRealPath()
        val draft = Files.createTempFile(real.parent, ".runner", ".yaml")
        try {
            Files.copy(real, draft, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES)
            draft.writeText(text)
            Files.move(draft, real, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            draft.deleteIfExists()
        }
        next
    }

    /** Writes [text] when there is no file yet. */
    fun createIfMissing(text: String) { if (!path.exists()) path.writeText(text) }

    private companion object { val LOCK = Any() }
}
