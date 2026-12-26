package dev.runner.coverage

import dev.runner.evidence.Step
import dev.runner.evidence.StepText
import dev.runner.evidence.withoutSecrets
import java.nio.file.Path

/**
 * A test as its report will name it. [computed]: the title is put together while the tests load, so the name here is not the real one. [code] is everything that runs for it: its body, the preparation and the helpers of its class.
 */
class TestCase(
    val name: String, val body: String, val before: String, val code: String, val variables: Map<String, String>,
    val tags: Set<String> = emptySet(), val file: String = "", val line: Int = 0, val computed: Boolean = false,
)

/** Finds tests in the source code of a tests folder: JUnit and TestNG in Kotlin and Java, Playwright in TypeScript and JavaScript. */
object TestSources {
    private val JVM_TEST = Regex("""@(?:org\.junit\.[\w.]*)?(?:Test|ParameterizedTest|RepeatedTest|TestFactory)\b""")
    private val JVM_BEFORE = Regex("""@(?:BeforeEach|BeforeMethod|Before|BeforeAll|BeforeClass|BeforeTest)\b""")
    private val TAG = Regex("""@[^\s"'`,\])]+""")
    private val JVM_TAG = Regex("""@Tag\s*\(\s*(?:value\s*=\s*)?"([^"]+)"|\bgroups\s*=\s*(?:[\[{]\s*)?((?:"[^"]+"\s*,?\s*)+)""")
    private val SPEC = Regex("""\.(spec|test)\.[cm]?[jt]sx?$""")

    fun find(folder: Path): List<TestCase> = all(folder).filter { !it.computed }

    /** Also those with a computed title. */
    fun all(folder: Path): List<TestCase> {
        val jvm = sourceFiles(folder, "kt", "java").flatMap { (file, text) -> if ("@" in text) jvm(Code(text), file.endsWith(".kt")) else emptyList() }
        val scripts = sourceFiles(folder, "ts", "js", "mts", "mjs", "cts", "cjs", "tsx", "jsx")
        // Playwright names files from the folder with the tests.
        val config = scripts.entries.firstOrNull { it.key.substringBeforeLast('.').let { name -> name == "playwright.config" } }?.value
        val root = config?.let { Regex("""\btestDir\s*:\s*['"](?:\./)?([^'"]+?)/?['"]""").find(it) }?.groupValues?.get(1)?.takeIf { it != "." }
        val words = wrappers(scripts.values)
        val specs = scripts.filterKeys { SPEC.containsMatchIn(it) }.flatMap { (file, text) -> playwright(Code(text), if (root != null) file.removePrefix("$root/") else file, words) }
        return jvm + specs
    }

    /** The words that begin a test and a group: `test` and `describe`, and what the project calls its own versions of them. */
    private class Words(val tests: Set<String>, val groups: Set<String>)

    private fun wrappers(sources: Collection<String>): Words {
        val tests = mutableSetOf("test", "it"); val groups = mutableSetOf("describe")
        val given = Regex("""\b(?:const|let|var)\s+(\w+)\s*(?::[^=;]+)?=\s*(\w+)((?:\s*\.\s*\w+)*)\s*(<|\(|;|\n|$)""")
        val renamed = Regex("""\b(\w+)\s+as\s+(\w+)\b""")
        val codes = sources.filter { "=" in it || " as " in it }.map { Code(it).bare }
        // A wrapper can wrap another one, from any file.
        do {
            val before = tests.size + groups.size
            for (code in codes) {
                for (match in given.findAll(code)) {
                    val (name, base, path) = match.destructured; val parts = path.split('.').map(String::trim).filter(String::isNotEmpty); val called = match.groupValues[4] == "(" || match.groupValues[4] == "<"
                    when {
                        base in tests && "describe" in parts && !called -> groups += name
                        base in groups && !called -> groups += name
                        base in tests && (parts == listOf("extend") || parts.isEmpty() && !called) -> tests += name
                        base == "mergeTests" -> tests += name
                    }
                }
                for (match in renamed.findAll(code)) { val (from, to) = match.destructured; if (from in tests) tests += to; if (from in groups) groups += to }
            }
        } while (tests.size + groups.size > before)
        return Words(tests, groups)
    }

    private class Method(val name: String, val body: IntRange, val isTest: Boolean, val isBefore: Boolean, val at: Int, val tags: Set<String> = emptySet())

    private fun jvm(code: Code, kotlin: Boolean): List<TestCase> {
        val pack = Regex("""^\s*package\s+([\w.]+)""", RegexOption.MULTILINE).find(code.bare)?.groupValues?.get(1)
        val classes = Regex("""\b(?:class|object)\s+(\w+)""").findAll(code.bare).mapNotNull { match ->
            val open = code.bare.indexOf('{', match.range.last).takeIf { it >= 0 } ?: return@mapNotNull null
            match.groupValues[1] to open..code.close(open)
        }.toList()
        val plain = withoutArguments(code)
        val marks = Regex("""@\w[\w.]*""")
        val methods = Regex(if (kotlin) """\bfun\s+(?:<[^>]*>\s*)?(?:[\w<>?]+\.)?(`[^`]+`|\w+)\s*(\()""" else """\b(?:void|[\w<>\[\],?]+)\s+(\w+)\s*(\()[^;{}]*\)\s*(?:throws[\w\s,.]+)?\{""").findAll(code.bare).mapNotNull { match ->
            val open = match.groups[2]!!.range.first
            val after = code.close(open) + 1
            val start = (after until code.bare.length).firstOrNull { code.bare[it] == '{' || code.bare[it] == '=' || code.bare[it] == ';' }?.takeIf { code.bare[it] != ';' } ?: return@mapNotNull null
            val body = if (code.bare[start] == '{') start..code.close(start) else start..expressionEnd(code, start)
            // Marks stand between the end of what came before and the name.
            val previous = plain.lastIndexOfAny(charArrayOf('}', ';', '{'), match.range.first - 1).coerceAtLeast(0)
            val above = plain.substring(previous, match.range.first)
            val name = code.text.substring(match.groups[1]!!.range).trim('`')
            if (name in setOf("if", "for", "while", "switch", "catch", "return", "new")) return@mapNotNull null
            Method(name, body, marks.findAll(above).any { JVM_TEST.matches(it.value) }, marks.findAll(above).any { JVM_BEFORE.matches(it.value) }, match.range.first, jvmTags(code.text.substring(previous, match.range.first)))
        }.toList()

        return methods.filter { it.isTest }.mapNotNull { test ->
            val around = classes.filter { test.at in it.second }.sortedBy { it.second.first }.ifEmpty { return@mapNotNull null }
            val inside = methods.filter { method -> method.at in around.last().second || around.any { method.at in it.second } }
            val before = inside.filter { it.isBefore }
            val helpers = reachable(code, listOf(test) + before, inside.filter { !it.isTest && !it.isBefore })
            val body = code.text.substring(test.body.first, minOf(test.body.last + 1, code.text.length))
            fun text(methods: List<Method>) = methods.joinToString("\n") { code.text.substring(it.body.first, minOf(it.body.last + 1, code.text.length)) }
            TestCase(
                name = listOfNotNull(pack, around.joinToString("$") { it.first }).joinToString(".") + "." + test.name,
                body = body, before = text(before), code = body + "\n" + text(before) + "\n" + text(helpers),
                variables = variables(code.bare.substring(around.first().second.first, minOf(around.first().second.last + 1, code.bare.length))),
                tags = test.tags + around.flatMap { (_, body) ->
                    val from = plain.lastIndexOfAny(charArrayOf('}', ';', '{'), body.first - 1).coerceAtLeast(0)
                    jvmTags(code.text.substring(from, body.first))
                },
            )
        }
    }

    private fun jvmTags(marks: String): Set<String> = JVM_TAG.findAll(marks).flatMap { match ->
        if (match.groupValues[1].isNotEmpty()) listOf(match.groupValues[1]) else Regex("\"([^\"]+)\"").findAll(match.groupValues[2]).map { it.groupValues[1] }.toList()
    }.map { "@" + it.removePrefix("@") }.toSet()

    /** The code with blank brackets after annotations, as in `@CsvSource({ "a", "b" })`, whose braces are not blocks. */
    private fun withoutArguments(code: Code): String {
        val out = StringBuilder(code.bare)
        for (mark in Regex("""@\w[\w.]*\s*\(""").findAll(code.bare)) for (i in mark.range.last..minOf(code.close(mark.range.last), out.length - 1)) if (out[i] != '\n') out[i] = ' '
        return out.toString()
    }

    /** A Kotlin function without braces ends at the first line break outside brackets that does not continue the expression. */
    private fun expressionEnd(code: Code, start: Int): Int {
        var i = start + 1
        while (i < code.bare.length) {
            when (code.bare[i]) {
                '(', '[', '{' -> i = code.close(i)
                '\n' -> if (code.bare.substring(start + 1, i).isNotBlank() && !Regex("""^\s*(\.|\?\.|\?:|[+&|])""").containsMatchIn(code.bare.substring(i + 1).take(60))) return i
            }
            i++
        }
        return code.bare.length - 1
    }

    private fun reachable(code: Code, from: List<Method>, helpers: List<Method>): List<Method> {
        val found = linkedSetOf<Method>()
        var next = from
        while (next.isNotEmpty()) {
            val text = next.joinToString("\n") { code.bare.substring(it.body.first, minOf(it.body.last + 1, code.bare.length)) }
            next = helpers.filter { it !in found && Regex("""(?<![\w.])${Regex.escape(it.name)}\s*\(""").containsMatchIn(text) }
            found += next
        }
        return found.toList()
    }

    /** Variable to the class it holds, from declarations such as `val cart = CartPage(driver)` and `CartPage cart`. */
    fun variables(bare: String): Map<String, String> = buildMap {
        for (rule in listOf("""\b(?:val|var|const|let)\s+(\w+)\s*(?::\s*(?:\w+\s*=\s*)?)?(?:=\s*)?(?:await\s+)?(?:new\s+)?([A-Z]\w*)""", """\b(?:val|var)\s+(\w+)\s+(?:get\(\)\s*=|by\s+lazy\s*\{)\s*([A-Z]\w*)""")) {
            for (match in Regex(rule).findAll(bare)) put(match.groupValues[1], match.groupValues[2])
        }
        for (match in Regex("""\b([A-Z]\w*)\s+(\w+)\s*(?:=|;)""").findAll(bare)) putIfAbsent(match.groupValues[2], match.groupValues[1])
    }

    private fun playwright(code: Code, file: String, words: Words): List<TestCase> {
        class Block(val title: String, val body: IntRange, val tags: Set<String>, val at: Int)
        fun blocks(rule: String) = Regex(rule).findAll(code.bare).mapNotNull { match ->
            val open = match.range.last
            val title = code.stringAt(open + 1) ?: return@mapNotNull null
            val details = code.parts(open).getOrNull(1)?.let(code::firstNonBlank)?.takeIf { code.bare[it] == '{' }?.let { code.fields(it)["tag"] }?.let(code::stringsIn).orEmpty()
            Block(title, open..code.close(open), (TAG.findAll(title).map { it.value } + details).toSet(), match.range.first)
        }.toList()
        val tests = words.tests.joinToString("|"); val groupWords = words.groups.joinToString("|")
        val groups = blocks("""(?<![\w.])(?:(?:$tests)\.)?(?:$groupWords)(?:\.\w+)*\s*\(""")
        val hooks = Regex("""(?<![\w.])(?:(?:$tests)\.)?beforeEach\s*\(""").findAll(code.bare).map { it.range.last..code.close(it.range.last) }.toList()
        val variables = variables(code.bare)
        return blocks("""(?<![\w.])(?:$tests)(?:\.(?:only|skip|fixme|fail|slow))?\s*\(""").map { test ->
            val around = groups.filter { test.body.first in it.body }.sortedBy { it.body.first }
            val before = hooks.filter { hook -> groups.filter { hook.first in it.body }.all { it in around } }.joinToString("\n") { code.text.substring(it.first, minOf(it.last + 1, code.text.length)) }
            val body = code.text.substring(test.body.first, minOf(test.body.last + 1, code.text.length))
            val titles = around.map { it.title } + test.title
            TestCase((listOf(file) + titles).joinToString(" › "), body, before, body + "\n" + before, variables, around.flatMap { it.tags }.toSet() + test.tags, file, code.text.substring(0, test.at).count { it == '\n' } + 1, titles.any { "\${" in it })
        }
    }

    // Steps for a bug report

    /** What the test does, read from its code. For when nothing was recorded while it ran. */
    fun steps(cases: List<TestCase>, name: String): List<Step> {
        val plain = name.replace(Regex("""^\[[^]]*] › """), "").replace(Regex(" #\\d+$"), "")
        val test = cases.let { all -> all.firstOrNull { it.name == plain } ?: all.firstOrNull { it.name == plain.replace(Regex("""\s?[(\[].*$"""), "") } } ?: return emptyList()
        return (sentences(test.before) + sentences(test.body)).take(30).map { Step(it) }
    }

    private val PRIVATE_CALL = Regex("log_?in|log_?on|sign|auth|credential|user|account|" + StepText.PRIVATE_NAMES, RegexOption.IGNORE_CASE)
    private val CALL = Regex("""^(?:return\s+|await\s+|(?:val|var|const|let)\s+\w+(?:\s*:\s*\w+)?\s*=\s*(?:await\s+)?)*(.+)$""")
    private val LOCATOR = Regex("""(?:By\.(?:id|cssSelector|xpath|name|className|linkText|css)|getBy\w+|locator|testId|findElement|\$)\s*\(\s*["'`]([^"'`]+)["'`]""")

    private fun sentences(code: String): List<String> = code.lines().map { it.substringBefore(" //").trim().trimEnd(';', '{', ',').trim() }
        .filter { it.isNotEmpty() && !it.startsWith("//") && !it.startsWith("*") && !it.startsWith("/*") && it.any(Char::isLetter) && "=>" !in it }
        .map { it.removePrefix("= ").removePrefix("=").removePrefix("{").removeSuffix("}").trim() }
        .mapNotNull { line -> CALL.find(line)?.groupValues?.get(1)?.trim()?.takeIf { '(' in it }?.let(::sentence) }

    private fun sentence(call: String): String? {
        val target = LOCATOR.findAll(call).lastOrNull()?.groupValues?.get(1)?.let { "\"$it\"" }
            ?: Regex("""(\w+)\.(?:click|sendKeys|fill|type|clear|submit)\s*\(""").find(call)?.groupValues?.get(1)?.let { "the ${words(it)}" }.orEmpty()
        val strings = Regex("""["'`]([^"'`]*)["'`]""").findAll(call).map { it.groupValues[1] }.toList()
        return when {
            Regex("""\b(get|goto|navigate|open|to)\s*\(\s*["'`](https?:|/)""").containsMatchIn(call) -> "Open ${withoutSecrets(strings.first())}"
            Regex("""\.(click|submit)\s*\(""").containsMatchIn(call) -> "Click $target"
            Regex("""\.(sendKeys|fill|type)\s*\(""").containsMatchIn(call) -> StepText.of("Fill", target, null).replace("\"\"", strings.lastOrNull()?.let { "\"$it\"" } ?: "a value")
            Regex("""^(assert\w*|expect|verify|should\w*|Assertions\.\w+)\s*\(""").containsMatchIn(call) || ".should" in call -> "Check: $call"
            else -> Regex("""^(?:this\.)?(?:(\w+)(?:\([^)]*\))?\.)?(\w+)\s*\(""").find(call)?.destructured?.let { (owner, method) ->
                if (method.first().isUpperCase() || owner in setOf("driver", "Thread", "page", "println", "log", "logger") || method in setOf("println", "repeat", "forEach", "apply", "also", "let", "run", "with")) null
                // What is passed to a sign-in is often a password.
                else if (PRIVATE_CALL.containsMatchIn("$owner $method")) listOf(words(owner).replaceFirstChar(Char::uppercase), words(method)).filter { it.isNotEmpty() }.joinToString(": ")
                else listOf(words(owner).replaceFirstChar(Char::uppercase), words(method)).filter { it.isNotEmpty() }.joinToString(": ") + strings.joinToString("") { " \"$it\"" }
            }
        }
    }
}
