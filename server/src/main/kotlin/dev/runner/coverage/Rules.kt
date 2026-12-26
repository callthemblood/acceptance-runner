package dev.runner.coverage

import dev.runner.run.findFiles
import kotlinx.serialization.Serializable
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.invariantSeparatorsPathString

/** A rule of the product, such as `CRT-1`, with the tests that name it. */
@Serializable data class CoveredRule(val id: String, val text: String, val file: String, val tests: List<String>)

object Rules {
    /**
     * Rules that the documents define. A document mentions many ids, but defines one where a table row, a heading or an item of a list begins with it,
     * or where an item of a list ends with it in brackets, as in `- Mail is sent once. (ORD-3, decided)`.
     * [id] is the pattern of an id.
     */
    fun read(root: Path, files: List<String>, id: Regex): List<CoveredRule> {
        val start = Regex("""^\s*(?:\||#{1,6}\s|[-*+]\s|\d+\.\s)?\s*(?:\[[ x]]\s*)?[*_`\[]*(${id.pattern})\b[*_`\]]*(?!-)(.*)$""")
        val end = Regex("""^\s*(?:[-*+]|\d+\.)\s+(.+?)\s*\((${id.pattern})(?:\s*[,;:][^()]*)?\)\.?\s*$""")
        val texts = files.flatMap { findFiles(root, it) }.distinct().associate { root.relativize(it).invariantSeparatorsPathString to it.readText().lines() }
        val first = texts.flatMap { (file, lines) ->
            lines.mapNotNull { line ->
                val match = start.find(line) ?: return@mapNotNull null
                val marked = line.trimStart().firstOrNull() in setOf('|', '#', '-', '*', '+', '`', '_', '[') || match.groupValues.last().trimStart().startsWith(":")
                if (!marked) return@mapNotNull null
                CoveredRule(match.groupValues[1], plain(match.groupValues.last()), file, emptyList())
            }
        }
        val last = texts.flatMap { (file, lines) -> lines.mapNotNull { line -> end.find(line)?.let { CoveredRule(it.groupValues[2], plain(it.groupValues[1]), file, emptyList()) } } }
        return (first + last).distinctBy { it.id }
    }

    /** The first cell with words after the id, or the rest of the line. */
    private fun plain(rest: String): String = (if ('|' in rest) rest.split('|').firstOrNull { it.isNotBlank() }.orEmpty() else rest)
        .replace(Regex("""\[([^]]+)]\([^)]*\)"""), "$1").replace(Regex("[*`]"), "").trim().trimStart(':', '.', '–', '—', '-').trim().let { if (it.length > 300) it.take(297) + "…" else it }

    /** Ids in the names of tests: each with the tests that have it. */
    fun inTests(tests: List<String>, id: Regex): Map<String, List<String>> {
        val whole = Regex("""(?<![\w-])(?:${id.pattern})(?![\w-])""")
        return tests.flatMap { test -> whole.findAll(test).map { it.value to test } }.groupBy({ it.first }, { it.second }).mapValues { it.value.distinct() }
    }
}
