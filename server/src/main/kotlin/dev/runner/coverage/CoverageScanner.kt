package dev.runner.coverage

import dev.runner.config.CoverageLink
import kotlinx.serialization.Serializable
import java.nio.file.Path
import kotlin.io.path.isDirectory

/** [via] says how Runner knows: the Page Object, `address`, `element` or `manual`. */
@Serializable data class PageTest(val name: String, val via: String)
@Serializable data class CoveredElement(val id: String, val tests: List<String>)
@Serializable data class CoveredPage(val folder: String, val path: String, val name: String, val elements: List<CoveredElement>, val tests: List<PageTest>)
@Serializable data class Coverage(
    val scannedAt: String,
    /** Folder key to branch and commit. */
    val commits: Map<String, String>,
    val pages: List<CoveredPage>,
    val tests: List<String>,
    /** What could not be read, in sentences. */
    val problems: List<String> = emptyList(),
) {
    val unlinked: List<String> get() = pages.flatMap { it.tests }.map { it.name }.toSet().let { linked -> tests.filter { it !in linked } }

    /** Together with the tests of another folder, on the same pages. */
    fun plus(other: Coverage) = copy(
        commits = commits + other.commits, tests = (tests + other.tests).distinct(), problems = (problems + other.problems).distinct(),
        pages = pages.zip(other.pages) { a, b ->
            a.copy(tests = (a.tests + b.tests).distinctBy { it.name }, elements = a.elements.zip(b.elements) { x, y -> x.copy(tests = (x.tests + y.tests).distinct()) })
        },
    )

    /** With the links the user made. They replace what the code seems to say about these tests. */
    fun with(links: List<CoverageLink>): Coverage {
        if (links.isEmpty()) return this
        val byTest = links.groupBy({ it.test }, { it.page })
        return copy(
            tests = (tests + byTest.keys).distinct(),
            pages = pages.map { page -> page.copy(tests = page.tests.filter { it.name !in byTest } + byTest.filterValues { page.path in it }.keys.map { PageTest(it, "manual") }) },
        )
    }
}

/** Finds out which tests touch which pages, by reading the code of both. Nothing is run. */
object CoverageScanner {
    class App(val key: String, val folder: Path, val source: String?, val attribute: String)
    class Tests(val folder: Path, val objects: String?)

    private class Element(val page: Int, val id: String)
    /** A class that stands for a page. [members]: method or field to the code of it. */
    private class PageObject(val name: String, val members: Map<String, Code>, val code: Code)

    fun scan(apps: List<App>, tests: Tests, scannedAt: String, commits: Map<String, String>): Coverage {
        val problems = mutableListOf<String>()
        val pages = apps.flatMap { app ->
            val finder = AppPages(app.folder, app.attribute)
            finder.find(app.source).map { app.key to it }.also {
                if (finder.skipped.isNotEmpty()) problems += "Some routes of folder ${app.key} could not be read: ${finder.skipped.distinct().take(5).joinToString()}${if (finder.skipped.distinct().size > 5) " and others" else ""}."
                if (it.isEmpty()) problems += "No pages were found in folder ${app.key}. Set \"pages\" for it, for example lib/features/*." }
        }
        if (pages.isNotEmpty() && pages.all { it.second.elements.isEmpty() }) problems += "No elements with ${apps.map { it.attribute }.distinct().joinToString()} were found, so only whole pages are counted."
        val cases = TestSources.find(tests.folder)
        if (cases.isEmpty()) problems += "No tests were found in the tests folder."

        val known = pages.flatMapIndexed { i, (_, page) -> page.elements.map { Element(i, it) } }
        val holders = known.groupBy { it.id }
        val index = Index(holders.keys)
        val objects = objects(tests)
        val pagesOf = objects.associateWith { pagesOf(it, pages.map { page -> page.second }, holders, index) }
        val byName = objects.associateBy { it.name }

        val pageTests = pages.map { linkedMapOf<String, String>() }
        val elementTests = mutableMapOf<Pair<Int, String>, MutableSet<String>>()
        for (case in cases) {
            val code = Code(case.code)
            val touched = touched(case, code, byName)
            for (page in touched.keys) for (i in pagesOf.getValue(page)) pageTests[i].putIfAbsent(case.name, page.name)
            val addresses = code.strings.map { it.second }.mapNotNull(::address)
            pages.forEachIndexed { i, (_, page) -> if (addresses.any { matches(page.path, it) }) pageTests[i].putIfAbsent(case.name, "address") }
            val mentioned = code.strings.map { it.second } + touched.values.flatten()
            for (id in mentioned.flatMapTo(linkedSetOf(), index::idsIn)) {
                val same = holders.getValue(id)
                // A menu is on every page. It counts only where the test is already.
                if (same.size == 1) pageTests[same.single().page].putIfAbsent(case.name, "element")
                for (element in same) if (case.name in pageTests[element.page]) elementTests.getOrPut(element.page to id) { linkedSetOf() } += case.name
            }
        }
        return Coverage(
            scannedAt, commits,
            pages.mapIndexed { i, (key, page) ->
                CoveredPage(key, page.path, page.name, page.elements.sorted().map { CoveredElement(it, elementTests[i to it].orEmpty().toList()) }, pageTests[i].map { PageTest(it.key, it.value) })
            },
            cases.map { it.name }.distinct(), problems,
        )
    }

    private fun objects(tests: Tests): List<PageObject> {
        val folder = tests.objects?.let { tests.folder.resolve(it.trim('/')).normalize() }?.takeIf { it.startsWith(tests.folder) && it.isDirectory() } ?: tests.folder
        return sourceFiles(folder, "kt", "java", "ts", "js", "mts", "mjs").values.flatMap { text ->
            val code = Code(text)
            Regex("""\b(?:class|object)\s+([A-Z]\w*)""").findAll(code.bare).mapNotNull { match ->
                val open = code.bare.indexOf('{', match.range.last).takeIf { it >= 0 } ?: return@mapNotNull null
                val body = Code(code.text.substring(open, minOf(code.close(open) + 1, code.text.length)))
                if (tests.objects == null && !match.groupValues[1].contains(Regex("Page|Screen|View|Dialog|Component|Form|Modal"))) null
                else PageObject(match.groupValues[1], members(body), body)
            }
        }.distinctBy { it.name }
    }

    /** Splits a class into its members. Each lasts until the next one, which is enough to see what it mentions. */
    private fun members(code: Code): Map<String, Code> {
        val starts = mutableListOf<Pair<String, Int>>()
        var i = 1
        val rule = Regex("""\G\s*(?:@\w+(?:\([^)]*\))?\s*)*(?:(?:public|private|protected|internal|readonly|override|open|static|final|async|suspend|lateinit|get)\s+)*(?:(?:fun|val|var)\s+)?(?:[\w<>\[\],.?]+\s+)?(\w+)\s*(?:[(=:;]|by\b|get\()""")
        while (i < code.bare.length) {
            if (code.bare[i].isWhitespace()) { i++; continue }
            val start = i
            rule.find(code.bare, i)?.takeIf { it.range.first == i }?.let { starts += it.groupValues[1] to i }
            while (i < code.bare.length && code.bare[i] != '\n' && code.bare[i] != ';') i = if (code.bare[i] in "({[") code.close(i) + 1 else i + 1
            i = maxOf(i + 1, start + 1)
        }
        // `this.save = page.getByTestId('save');` in a constructor says what the field is.
        val filled = Regex("""\bthis\.(\w+)\s*=(?![=>])""").findAll(code.bare).map { match ->
            val next = Regex(""";|\n\s*(?:this\.|})""").find(code.bare, match.range.last)?.range?.first ?: code.bare.length
            match.groupValues[1] to code.text.substring(match.range.last + 1, next)
        }.groupBy({ it.first }, { it.second })
        return starts.mapIndexed { n, (name, start) -> name to code.text.substring(start, starts.getOrNull(n + 1)?.second ?: code.text.length) }
            .groupBy({ it.first }, { it.second }).mapValues { (name, texts) -> Code((texts.take(1) + filled[name].orEmpty()).joinToString("\n")) }
    }

    private fun pagesOf(page: PageObject, pages: List<AppPage>, holders: Map<String, List<Element>>, index: Index): Set<Int> {
        val byAddress = page.code.strings.mapNotNull { address(it.second) }.filter { it != "/" }.flatMap { address -> pages.indices.filter { matches(pages[it].path, address) } }
        val name = key(page.name.replace(Regex("(PageObject|Page|Screen|View|Dialog|Component|Form|Modal|Po)$"), ""))
        val byName = pages.indices.filter { i -> key(pages[i].name) == name || pages[i].path.substringAfterLast('/').let { it.isNotEmpty() && !it.startsWith(":") && key(it) == name } }
        (byAddress + byName).toSet().ifEmpty { null }?.let { return it }
        // Elements that few pages have say more about the page than a menu that all have.
        val scores = page.code.strings.flatMapTo(linkedSetOf()) { index.idsIn(it.second) }.flatMap { holders.getValue(it) }
            .groupBy { it.page }.mapValues { (_, own) -> own.sumOf { 1.0 / holders.getValue(it.id).size } }
        val best = scores.values.maxOrNull() ?: return emptySet()
        return scores.filterValues { it >= best * 0.9 && it >= 0.5 }.keys
    }

    /** Page Objects that the test uses, each with the strings in the members it calls. */
    private fun touched(case: TestCase, code: Code, objects: Map<String, PageObject>): Map<PageObject, List<String>> {
        val used = Regex("""\w+""").findAll(code.bare).map { it.value }.toSet()
        val found = linkedMapOf<PageObject, List<String>>()
        val queue = ArrayDeque(objects.values.filter { page ->
            page.name in used || used.any { case.variables[it] == page.name } || page.name.replaceFirstChar(Char::lowercase) in used
        })
        while (queue.isNotEmpty()) {
            val page = queue.removeFirst()
            if (page in found) continue
            // A method leads to the fields it mentions, and may return the next page.
            val members = linkedSetOf<String>()
            var next = page.members.keys.filter { it in used && it != page.name }
            while (next.isNotEmpty()) {
                members += next
                val mentioned = next.flatMap { Regex("""\w+""").findAll(page.members.getValue(it).bare).map { word -> word.value } }.toSet()
                next = page.members.keys.filter { it in mentioned && it !in members }
                objects.values.filterTo(queue) { it !== page && it.name in mentioned }
            }
            found[page] = members.flatMap { page.members.getValue(it).strings.map { string -> string.second } }
        }
        return found
    }

    private fun key(name: String) = words(name).filter { it.isLetterOrDigit() }.removeSuffix("s")

    /** The path of an address in a string, without query, or null when it is something else. */
    private fun address(text: String): String? = when {
        text.startsWith("/") && !text.startsWith("//") && ' ' !in text -> text
        text.startsWith("http://") || text.startsWith("https://") -> "/" + text.substringAfter("://").substringAfter('/', "")
        else -> null
    }?.substringBefore('?')?.substringBefore('#')?.let { if (it.length > 1) it.trimEnd('/') else it }

    /** `/leads/:id` fits `/leads/12` and `/leads/$id`. */
    private fun matches(route: String, address: String): Boolean {
        val a = route.split('/'); val b = address.split('/')
        return a.size == b.size && a.indices.all { a[it] == b[it] || (a[it].startsWith(":") && b[it].isNotEmpty()) }
    }

    /** Finds elements in the strings of the tests: the id itself or a selector with it, such as `[data-testid="save"]`. */
    private class Index(ids: Set<String>) {
        private val plain = ids.filterTo(hashSetOf()) { !it.endsWith("*") }
        private val starts = ids.filter { it.endsWith("*") }.map { it.dropLast(1) }
        private val found = hashMapOf<String, Set<String>>()

        fun idsIn(text: String): Set<String> = found.getOrPut(text) {
            buildSet {
                if (text in plain) add(text)
                val parts = text.indices.filter { text[it] in "= \t\n\"'[(" }.mapNotNull { at ->
                    val end = text.indexOfAny(charArrayOf('"', '\'', ']', ')'), at + 1)
                    if (end < 0) null else text.substring(at + 1, end)
                }
                parts.filterTo(this) { it in plain }
                for (start in starts) if (text.startsWith(start) || Regex("""=\s*["']?${Regex.escape(start)}""").containsMatchIn(text)) add("$start*")
            }
        }
    }
}
