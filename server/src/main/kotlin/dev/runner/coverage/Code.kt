package dev.runner.coverage

import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import kotlin.io.path.extension
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.name
import kotlin.io.path.readText

/**
 * Source code that can be searched without a compiler. [bare] has the same length as [text], but comments and the insides of strings
 * are blank there, so that a bracket or a word found in it is really code.
 */
class Code(val text: String) {
    val bare: String
    /** The strings of the code with the place of their first character. */
    val strings: List<Pair<Int, String>>

    init {
        val out = StringBuilder(text)
        val found = mutableListOf<Pair<Int, String>>()
        fun blank(from: Int, to: Int) { for (i in from until minOf(to, out.length)) if (out[i] != '\n') out[i] = ' ' }
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                text.startsWith("//", i) -> { val end = text.indexOf('\n', i).let { if (it < 0) text.length else it }; blank(i, end); i = end }
                text.startsWith("/*", i) -> { val end = text.indexOf("*/", i + 2).let { if (it < 0) text.length else it + 2 }; blank(i, end); i = end }
                text.startsWith("\"\"\"", i) -> { val end = text.indexOf("\"\"\"", i + 3).let { if (it < 0) text.length else it }; found += i + 3 to text.substring(i + 3, end); blank(i + 3, end); i = end + 3 }
                c == '"' || c == '\'' || (c == '`' && !isKotlinName(i)) -> {
                    var end = i + 1
                    while (end < text.length && text[end] != c && (c == '`' || text[end] != '\n')) end += if (text[end] == '\\') 2 else 1
                    end = minOf(end, text.length)
                    found += i + 1 to text.substring(i + 1, end); blank(i + 1, end); i = end + 1
                }
                c == '`' -> i = text.indexOf('`', i + 1).let { if (it < 0) text.length else it + 1 }
                else -> i++
            }
        }
        bare = out.toString()
        strings = found
    }

    private val byStart by lazy { strings.toMap() }

    /** Kotlin writes names with spaces in the same marks that TypeScript uses for strings. */
    private fun isKotlinName(at: Int) = Regex("""(fun|class|\.)\s*$""").containsMatchIn(text.substring(maxOf(0, at - 8), at))

    /** The place of the bracket that closes the one at [open], or the end of the text. */
    fun close(open: Int): Int {
        val pair = when (bare[open]) { '(' -> ')'; '[' -> ']'; '{' -> '}'; else -> '>' }
        var depth = 0
        for (i in open until bare.length) {
            if (bare[i] == bare[open]) depth++ else if (bare[i] == pair && --depth == 0) return i
        }
        return bare.length
    }

    fun stringsIn(range: IntRange): List<String> = strings.filter { it.first in range }.map { it.second }
    /** The string that starts at or right after [from], if the code there is a string. */
    fun stringAt(from: Int): String? {
        val start = (from until bare.length).firstOrNull { !bare[it].isWhitespace() } ?: return null
        return byStart[start + 1]
    }

    /** The parts between commas inside the brackets at [open], as ranges of the text. */
    fun parts(open: Int): List<IntRange> {
        val end = close(open)
        val parts = mutableListOf<IntRange>()
        var start = open + 1; var i = start
        while (i < end) {
            when (bare[i]) {
                '(', '[', '{' -> i = close(i)
                ',' -> { parts += start until i; start = i + 1 }
            }
            i++
        }
        if (bare.substring(minOf(start, end), end).isNotBlank()) parts += start until end
        return parts
    }

    /** The fields of the object literal at [open]: name to the range of its value. */
    fun fields(open: Int): Map<String, IntRange> = parts(open).mapNotNull { part ->
        Regex("""^\s*["']?(\w+)["']?\s*:""").find(text.substring(part))?.let { it.groupValues[1] to part.first + it.range.last + 1..part.last }
    }.toMap()

    fun firstNonBlank(range: IntRange): Int? = range.firstOrNull { !bare[it].isWhitespace() }
}

private val SKIPPED = setOf("node_modules", "dist", "build", ".git", ".gradle", ".angular", ".next", "coverage", "target", ".runner")

/** Source files below [folder] with one of these extensions, read once. Paths are relative to [folder]. */
fun sourceFiles(folder: Path, vararg extensions: String): Map<String, String> {
    val found = sortedMapOf<String, String>()
    Files.walkFileTree(folder, object : SimpleFileVisitor<Path>() {
        override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes) = if (dir != folder && dir.name in SKIPPED) FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE
        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
            if (attrs.isRegularFile && file.extension in extensions && attrs.size() < 1_000_000) found[folder.relativize(file).invariantSeparatorsPathString] = file.readText()
            return FileVisitResult.CONTINUE
        }
        override fun visitFileFailed(file: Path, exc: java.io.IOException) = FileVisitResult.CONTINUE
    })
    return found
}

/** `OrderHistoryPage` to `order history page`. */
fun words(name: String): String = name.replace(Regex("([a-z0-9])([A-Z])"), "$1 $2").replace(Regex("[_-]+"), " ").trim().lowercase()

/** `./cart/cart.page` seen from `src/app/routes.ts` to `src/app/cart/cart.page`. */
internal fun resolveImport(from: String, path: String): String? {
    if (!path.startsWith(".")) return null
    val parts = (from.substringBeforeLast('/', "").split('/') + path.split('/')).filter { it.isNotEmpty() && it != "." }
    val result = ArrayDeque<String>()
    for (part in parts) if (part == "..") { if (result.isEmpty()) return null; result.removeLast() } else result += part
    return result.joinToString("/")
}
