package dev.runner.coverage

import dev.runner.config.CoverageConfig
import dev.runner.config.CoverageLink
import kotlinx.serialization.Serializable
import java.nio.file.Path
import kotlin.io.path.isDirectory

/** [via] says how Runner knows: a tag, the Page Object, `address`, `element` or `manual`. */
@Serializable data class PageTest(val name: String, val via: String)
@Serializable data class CoveredElement(val id: String, val tests: List<String>)
@Serializable data class CoveredPage(val folder: String, val path: String, val name: String, val elements: List<CoveredElement>, val tests: List<PageTest>,
    /** The tag that ties tests to this page. Null when the project has no tags. */
    val tag: String? = null,
)
@Serializable data class Coverage(
    val scannedAt: String,
    /** Folder key to branch and commit. */
    val commits: Map<String, String>,
    val pages: List<CoveredPage>,
    val tests: List<String>,
    /** What could not be read, in sentences. */
    val problems: List<String> = emptyList(),
    /** `list` when the framework listed the tests itself, `code` when Runner read them. */
    val source: String = "code",
    /** Tags of tests that are no page, such as `@smoke`. */
    val otherTags: List<String> = emptyList(),
    val rules: List<CoveredRule> = emptyList(),
    /** Ids in the names of tests that no document defines, with the tests. */
    val unknownRules: Map<String, List<String>> = emptyMap(),
) {
    val unlinked: List<String> get() = pages.flatMap { it.tests }.map { it.name }.toSet().let { linked -> tests.filter { it !in linked } }

    /** Together with the tests of another folder, on the same pages. */
    fun plus(other: Coverage) = copy(
        commits = commits + other.commits, tests = (tests + other.tests).distinct(), problems = (problems + other.problems).distinct(),
        pages = pages.zip(other.pages) { a, b ->
            a.copy(tag = a.tag ?: b.tag, tests = (a.tests + b.tests).distinctBy { it.name }, elements = a.elements.zip(b.elements) { x, y -> x.copy(tests = (x.tests + y.tests).distinct()) })
        },
        source = if (source == other.source) source else "code", otherTags = (otherTags + other.otherTags).distinct(),
        rules = rules.zip(other.rules) { a, b -> a.copy(tests = (a.tests + b.tests).distinct()) },
        unknownRules = (unknownRules.keys + other.unknownRules.keys).associateWith { (unknownRules[it].orEmpty() + other.unknownRules[it].orEmpty()).distinct() },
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
    /** [listed]: what the framework says about its tests, or null to go by the code alone. */
    class Tests(val folder: Path, val objects: String?, val listed: List<ListedTest>? = null)

    private class Element(val page: Int, val id: String)
    /** A class that stands for a page. [members]: method or field to the code of it. */
    private class PageObject(val name: String, val members: Map<String, Code>, val code: Code)

    fun scan(apps: List<App>, tests: Tests, scannedAt: String, commits: Map<String, String>, how: CoverageConfig = CoverageConfig(), rules: List<CoveredRule> = emptyList()): Coverage {
        val problems = mutableListOf<String>()
        val pages = apps.flatMap { app ->
            val finder = AppPages(app.folder, app.attribute)
            finder.find(app.source).map { app.key to if (how.elements) it else it.copy(elements = emptySet()) }.also {
                if (finder.skipped.isNotEmpty()) problems += "Some routes of folder ${app.key} could not be read: ${finder.skipped.distinct().take(5).joinToString()}${if (finder.skipped.distinct().size > 5) " and others" else ""}."
                if (it.isEmpty()) problems += "No pages were found in folder ${app.key}. Set \"pages\" for it, for example lib/features/*." }
        }.filterNot { (_, page) -> how.exclude.any { pattern -> glob(pattern).let { it.matches(page.path) || it.matches(page.path.trim('/')) || it.matches(page.name) } } }
        val cases = cases(tests, problems)
        val expected = pages.map { (_, page) -> how.tag.replace("{page}", tagName(page)) }
        val byTag = expected.indices.groupBy { tagKey(expected[it]) }
        val tagged = cases.any { it.tags.isNotEmpty() }
        if (how.elements && pages.isNotEmpty() && pages.all { it.second.elements.isEmpty() } && cases.none { case -> case.tags.any { tagKey(it) in byTag } }) problems += "No elements with ${apps.map { it.attribute }.distinct().joinToString()} were found, so only whole pages are counted."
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
            val own = case.tags.flatMap { tag -> byTag[tagKey(tag)].orEmpty().map { it to tag } }
            for ((i, tag) in own) pageTests[i].putIfAbsent(case.name, "tag $tag")
            // Whoever wrote the tags knows better than the code: a test passes many pages on its way.
            fun link(i: Int, via: String) { if (own.isEmpty()) pageTests[i].putIfAbsent(case.name, via) }
            val code = Code(case.code)
            val touched = touched(case, code, byName)
            for (page in touched.keys) for (i in pagesOf.getValue(page)) link(i, page.name)
            val addresses = code.strings.map { it.second }.mapNotNull(::address)
            pages.forEachIndexed { i, (_, page) -> if (addresses.any { matches(page.path, it) }) link(i, "address") }
            val mentioned = code.strings.map { it.second } + touched.values.flatten()
            for (id in mentioned.flatMapTo(linkedSetOf(), index::idsIn)) {
                val same = holders.getValue(id)
                // A menu is on every page. It counts only where the test is already.
                if (same.size == 1) link(same.single().page, "element")
                for (element in same) if (case.name in pageTests[element.page]) elementTests.getOrPut(element.page to id) { linkedSetOf() } += case.name
            }
        }
        val names = cases.map { it.name }.distinct()
        val mentioned = if (how.rules.isEmpty()) emptyMap() else Rules.inTests(names, Regex(how.ruleId))
        return Coverage(
            scannedAt, commits,
            pages.mapIndexed { i, (key, page) ->
                CoveredPage(key, page.path, page.name, page.elements.sorted().map { CoveredElement(it, elementTests[i to it].orEmpty().toList()) }, pageTests[i].map { PageTest(it.key, it.value) }, expected[i].takeIf { tagged })
            },
            names, problems, if (tests.listed != null) "list" else "code",
            cases.flatMap { it.tags }.distinct().filter { tagKey(it) !in byTag }.sorted(),
            rules.map { it.copy(tests = mentioned[it.id].orEmpty()) }, if (how.rules.isEmpty()) emptyMap() else (mentioned - rules.map { it.id }.toSet()).toSortedMap(),
        )
    }

    /** The tests as the framework lists them, each with its code where that can be found: by its name, or by its line when the title is computed. */
    private fun cases(tests: Tests, problems: MutableList<String>): List<TestCase> {
        val read = TestSources.all(tests.folder)
        if (tests.listed == null) {
            read.count { it.computed }.takeIf { it > 0 }?.let { problems += "$it ${if (it == 1) "test has a title that is" else "tests have titles that are"} put together while the tests load, so the code does not say ${if (it == 1) "it" else "them"}. Set coverage.tests to list for a Playwright folder." }
            return read.filter { !it.computed }
        }
        val byName = read.associateBy { it.name }; val byLine = read.associateBy { it.file to it.line }
        return tests.listed.map { test ->
            val code = byName[test.name] ?: byLine[test.file to test.line]
            TestCase(test.name, code?.body.orEmpty(), code?.before.orEmpty(), code?.code.orEmpty(), code?.variables.orEmpty(), test.tags, test.file, test.line)
        }
    }

    /** `lib/features/check_out` is `check_out`, `/admin/users/:id` is `users`, the start page is `home`. */
    private fun tagName(page: AppPage) = page.path.split('/').lastOrNull { it.isNotEmpty() && it.first() !in ":*[" } ?: "home"
    private fun tagKey(tag: String) = tag.lowercase().replace('-', '_')
    private fun glob(pattern: String) = Regex(pattern.split('*').joinToString(".*", transform = Regex::escape), RegexOption.IGNORE_CASE)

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
