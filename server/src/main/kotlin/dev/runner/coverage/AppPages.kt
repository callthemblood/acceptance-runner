package dev.runner.coverage

import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText

/** A page of the application. An element that is built from parts, such as `row-` and a number, ends with `*`. */
data class AppPage(val path: String, val name: String, val elements: Set<String>)

/** Finds the pages of an application folder and the elements that tests can address on them. */
class AppPages(private val folder: Path, private val attribute: String = "data-testid") {
    /** Paths of routes that could not be worked out from the code. */
    val skipped = mutableListOf<String>()

    /** `paths` of the TypeScript configuration: the start of an import to a folder. */
    private val aliases: List<Pair<String, String>> by lazy {
        listOf("tsconfig.json", "tsconfig.base.json", "tsconfig.app.json", "jsconfig.json").map(folder::resolve).filter { it.exists() }.flatMap { file ->
            val code = Code(file.readText())
            val base = Regex(""""baseUrl"\s*:\s*"([^"]*)"""").find(code.text)?.groupValues?.get(1)?.removePrefix("./")?.trim('/')?.takeIf { it != "." }.orEmpty()
            fun below(path: String) = listOf(base, path.removePrefix("./").trim('/')).filter { it.isNotEmpty() }.joinToString("/")
            Regex(""""paths"\s*:\s*\{([^}]*)}""").find(code.text)?.groupValues?.get(1).orEmpty().let { Regex(""""([^"]+)"\s*:\s*\[\s*"([^"]+)"""").findAll(it) }
                .map { it.groupValues[1].removeSuffix("*") to below(it.groupValues[2].removeSuffix("*")) }.toList() + if (base.isEmpty()) emptyList() else listOf("" to base)
        }.sortedByDescending { it.first.length } + listOf("@/" to "src", "~/" to "src", "src/" to "src")
    }
    private fun resolve(from: String, path: String): String? =
        if (path.startsWith(".")) resolveImport(from, path) else aliases.firstOrNull { path.startsWith(it.first) }?.let { (start, target) -> listOf(target, path.removePrefix(start).trim('/')).filter { it.isNotEmpty() }.joinToString("/") }

    /** The text of a value: a string, or a constant such as `ROUTES.CART`. */
    private fun string(code: Code, range: IntRange, all: Collection<Code>): String? {
        code.stringAt(range.first)?.let { return it }
        val name = code.text.substring(range).trim().removePrefix("{").removeSuffix("}").trim()
        val parts = name.split('.').takeIf { parts -> parts.all { Regex("[A-Za-z_]\\w*").matches(it) } } ?: return null
        for (other in listOf(code) + all) {
            val start = Regex("""\b(?:const|let|enum|readonly)\s+${parts.first()}\b[^={]*=?\s*""").find(other.bare) ?: continue
            if (parts.size == 1) return other.stringAt(start.range.last + 1) ?: continue
            val open = other.bare.indexOf('{', start.range.first).takeIf { it >= 0 } ?: continue
            var inside = open..other.close(open)
            for (part in parts.drop(1).dropLast(1)) inside = Regex("\\b$part\\s*:\\s*\\{").find(other.bare.substring(inside))?.let { inside.first + it.range.last..other.close(inside.first + it.range.last) } ?: return null
            Regex("\\b${parts.last()}\\s*[:=]\\s*").find(other.bare.substring(inside.first, minOf(inside.last + 1, other.bare.length)))?.let { return other.stringAt(inside.first + it.range.last + 1) }
        }
        return null
    }

    /** [source]: `angular-routes`, `react-routes`, a pattern such as `lib/features` with a star, or null to look for the first that fits. */
    fun find(source: String?): List<AppPage> = when (source) {
        "angular-routes" -> angular()
        "react-routes" -> react()
        null -> when {
            folder.resolve("angular.json").exists() -> angular()
            folder.resolve("package.json").exists() -> react()
            folder.resolve("lib/features").isDirectory() -> folders("lib/features/*")
            else -> angular().ifEmpty { react() }
        }
        else -> folders(source)
    }

    private fun folders(pattern: String): List<AppPage> {
        val parent = folder.resolve(pattern.removeSuffix("/*").trim('/')).normalize()
        if (!parent.startsWith(folder) || !parent.isDirectory()) return emptyList()
        return parent.listDirectoryEntries().filter { it.isDirectory() && !it.name.startsWith(".") }.sorted().map { page ->
            val text = sourceFiles(page, "dart", "ts", "tsx", "js", "jsx", "html", "vue", "svelte").values.joinToString("\n")
            val keys = Regex("""\b(?:Value)?Key\(\s*['"]([^'"$]+)['"]\s*\)""").findAll(text).map { it.groupValues[1] } + Regex("""\bidentifier:\s*['"]([^'"$]+)['"]""").findAll(text).map { it.groupValues[1] }
            AppPage(page.name, words(page.name), elements(text) + keys)
        }
    }

    /** Values of the test attribute in a template, also when Angular or React compute them. */
    private fun elements(template: String): Set<String> {
        val name = Regex.escape(attribute)
        val plain = Regex("""(?<![\w.\[-])$name\s*=\s*(?:"([^"{}]+)"|'([^'{}]+)')""").findAll(template).map { it.groupValues[1] + it.groupValues[2] }
        val bound = Regex("""\[(?:attr\.)?$name]\s*=\s*"([^"]+)"|(?<![\w-])$name\s*=\s*\{([^}]*(?:\$\{[^}]*}[^}]*)*)}|(?<![\w.-])$name\s*=\s*"([^"]*\{\{.*?}}[^"]*)"""").findAll(template).mapNotNull { match ->
            computed(match.groupValues.drop(1).first { it.isNotEmpty() })
        }
        return (plain + bound).map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    }

    /** `'row-' + id` and `row-${id}` become `row-*`. A value without any text says nothing. */
    private fun computed(expression: String): String? {
        val text = expression.trim()
        Regex("""^['"`]([^'"`$]+)['"`]$""").find(text)?.let { return it.groupValues[1] }
        val start = Regex("""^`([^$`]+)\$""").find(text) ?: Regex("""^['"]([^'"]+)['"]\s*\+""").find(text) ?: Regex("""^([\w-]+)\{\{""").find(text)
        return start?.let { it.groupValues[1] + "*" }
    }

    // Angular

    private class Component(val name: String, val template: String)

    private fun angular(): List<AppPage> {
        val sources = sourceFiles(folder, "ts").filterKeys { !it.endsWith(".spec.ts") && !it.endsWith(".d.ts") }.mapValues { Code(it.value) }
        val templates = sourceFiles(folder, "html")
        val bySelector = mutableMapOf<String, Component>(); val byName = mutableMapOf<String, Component>()
        for ((file, code) in sources) for (mark in Regex("""@Component\s*\(\s*\{""").findAll(code.bare)) {
            val open = mark.range.last
            val fields = code.fields(open)
            fun string(name: String) = fields[name]?.let { code.stringAt(it.first) }
            val name = Regex("""class\s+(\w+)""").find(code.bare, code.close(open))?.groupValues?.get(1) ?: continue
            val template = string("template") ?: string("templateUrl")?.let { templates[resolveImport(file, if (it.startsWith(".")) it else "./$it")] }.orEmpty()
            val component = Component(name, template)
            byName[name] = component
            string("selector")?.split(',')?.forEach { bySelector[it.trim()] = component }
        }
        fun all(component: Component, seen: MutableSet<String>): Set<String> {
            if (!seen.add(component.name)) return emptySet()
            return elements(component.template) + Regex("""<([a-z][\w]*(?:-[\w]+)+)""").findAll(component.template).mapNotNull { bySelector[it.groupValues[1]] }.flatMap { all(it, seen) }
        }

        val pages = mutableListOf<AppPage>()
        val visited = mutableSetOf<String>()
        fun walk(file: String, open: Int, above: String) {
            val code = sources.getValue(file)
            for (part in code.parts(open)) {
                val start = code.firstNonBlank(part)?.takeIf { code.bare[it] == '{' } ?: continue
                val fields = code.fields(start)
                val place = fields["path"] ?: continue
                val own = string(code, place, sources.values) ?: run { skipped += code.text.substring(place).trim(); null } ?: continue
                if (own == "**" || "redirectTo" in fields) continue
                val path = join(above, own)
                val children = fields["children"]?.let { code.firstNonBlank(it) }?.takeIf { code.bare[it] == '[' }
                val component = fields["component"]?.let { code.text.substring(it).trim() } ?: fields["loadComponent"]?.let { imported(code, it, file)?.let { (target, name) ->
                    name ?: sources.keys.firstOrNull { source -> source == "$target.ts" }?.let { source -> Regex("""export\s+default\s+class\s+(\w+)""").find(sources.getValue(source).bare)?.groupValues?.get(1) } } }
                when {
                    children != null -> walk(file, children, path)
                    "loadChildren" in fields -> {
                        val (target, name) = imported(code, fields.getValue("loadChildren"), file) ?: continue
                        val next = "$target.ts".takeIf { it in sources } ?: continue
                        if (visited.add("$path $next")) routes(sources.getValue(next), name).ifEmpty { routes(sources.getValue(next), null) }.forEach { walk(next, it, path) }
                    }
                    component != null -> pages += AppPage(path, words(component.removeSuffix("Component").removeSuffix("Page")), byName[component]?.let { all(it, mutableSetOf()) }.orEmpty())
                }
            }
        }
        val lazy = sources.values.flatMap { code -> Regex("""loadChildren""").findAll(code.bare).toList() }.isNotEmpty()
        val lazyTargets = if (!lazy) emptySet() else sources.flatMap { (file, code) ->
            Regex("""loadChildren\s*:""").findAll(code.bare).mapNotNull { imported(code, it.range.last + 1..minOf(it.range.last + 400, code.text.length - 1), file)?.first?.plus(".ts") }
        }.toSet()
        for ((file, code) in sources) if (file !in lazyTargets) routes(code, null).forEach { walk(file, it, "") }
        // A lazy module often keeps its routes in a file of its own, which nothing names directly.
        return pages.distinctBy { it.path }.sortedBy { it.path }
    }

    /** Where arrays of routes begin. [name] limits it to one constant. */
    private fun routes(code: Code, name: String?): List<Int> {
        val constant = if (name == null) """\w+""" else Regex.escape(name)
        return (Regex("""\b$constant\s*:\s*(?:Routes|Route\s*\[\s*]|RouteObject\s*\[\s*])\s*=\s*(\[)""").findAll(code.bare) +
            Regex("""\bconst\s+$constant\s*=\s*(\[)[^;]*?]\s*(?:as|satisfies)\s+(?:Routes|RouteObject)\b""").findAll(code.bare) +
            if (name == null) Regex("""\b(?:provideRouter|forRoot|forChild|createBrowserRouter|createHashRouter|createMemoryRouter|useRoutes)\s*\(\s*(\[)""").findAll(code.bare) else emptySequence())
            .map { it.groups[1]!!.range.first }.toList().ifEmpty {
                Regex("""\bexport\s+default\s*(\[)[^;]*?]\s*(?:as|satisfies)\s+(?:Routes|Route\b|RouteObject)""").findAll(code.bare).map { it.groups[1]!!.range.first }.toList()
            }
    }

    /** `import('./x').then(m => m.Y)` in [range]: the file without its extension and the name. */
    private fun imported(code: Code, range: IntRange, from: String): Pair<String, String?>? {
        val call = Regex("""import\s*\(""").find(code.bare.substring(range)) ?: return null
        val target = code.stringAt(range.first + call.range.last + 1)?.let { resolve(from, it) } ?: return null
        return target.removeSuffix(".js").removeSuffix(".ts") to Regex("""=>\s*\(?\s*\{?\s*\w+\.(\w+)""").find(code.bare.substring(range))?.groupValues?.get(1)
    }

    private fun join(above: String, own: String) = "/" + (above.split('/') + own.split('/')).filter { it.isNotEmpty() }.joinToString("/")

    // React

    private fun react(): List<AppPage> {
        val sources = sourceFiles(folder, "tsx", "jsx", "ts", "js").filterKeys { !Regex("""\.(test|spec|config|d)\.\w+$""").containsMatchIn(it) }.mapValues { Code(it.value) }
        fun file(target: String) = listOf("", ".tsx", ".jsx", ".ts", ".js", "/index.tsx", "/index.jsx", "/index.ts", "/index.js").map { target + it }.firstOrNull { it in sources }

        /** The file of a component used in [from], and its name there. */
        fun locate(from: String, name: String): Pair<String, String>? {
            val code = sources.getValue(from)
            if (Regex("""\b(?:function|const|class|let)\s+$name\b""").containsMatchIn(code.bare)) {
                val lazy = Regex("""\bconst\s+$name\s*=\s*(?:React\.)?lazy\s*\(""").find(code.bare)
                if (lazy == null) return from to name
                return imported(code, lazy.range.last..code.close(lazy.range.last).coerceAtMost(code.text.length - 1), from)?.let { (target, _) -> file(target)?.let { it to "default" } }
            }
            for (line in Regex("""import\s+([^;'"]*?)\s+from\s*['"]""").findAll(code.bare)) {
                val names = line.groupValues[1]
                val own = Regex("""(\w+)\s+as\s+$name\b""").find(names)?.groupValues?.get(1) ?: name.takeIf { Regex("""\b$name\b""").containsMatchIn(names) } ?: continue
                val target = code.stringAt(line.range.last)?.let { resolve(from, it) }?.let(::file) ?: return null
                return target to if (Regex("""^$name\b""").containsMatchIn(names.trim())) "default" else own
            }
            return null
        }
        fun body(file: String, name: String): String {
            val code = sources.getValue(file)
            val own = if (name != "default") name else Regex("""export\s+default\s+(?:function\s+|class\s+)?(\w+)""").find(code.bare)?.groupValues?.get(1)
            val start = own?.let { Regex("""\b(?:function|const|class|let)\s+$it\b""").find(code.bare) } ?: return code.text
            // The body ends where the next thing begins at the start of a line.
            val end = Regex("""\n(?=(?:export\s|function\s|const\s|class\s|let\s))""").find(code.bare, start.range.last)?.range?.first ?: code.text.length
            return code.text.substring(start.range.first, end)
        }
        fun all(at: Pair<String, String>, seen: MutableSet<Pair<String, String>>): Set<String> {
            if (!seen.add(at) || seen.size > 300) return emptySet()
            val text = body(at.first, at.second)
            return elements(text) + Regex("""<([A-Z]\w*)""").findAll(text).map { it.groupValues[1] }.distinct().mapNotNull { locate(at.first, it) }.flatMap { all(it, seen) }
        }
        /** The page in `<RequireAuth><CartPage/></RequireAuth>`: the innermost component, not counting those in properties. */
        fun shown(code: Code, range: IntRange): String? {
            val text = StringBuilder(code.bare.substring(range))
            var i = 0
            while (i < text.length) { if (text[i] == '{') { val end = code.close(range.first + i) - range.first; for (k in i until minOf(end + 1, text.length)) text[k] = ' '; i = end }; i++ }
            return Regex("""<([A-Z]\w*)""").findAll(text).lastOrNull()?.groupValues?.get(1) ?: Regex("""^\s*([A-Z]\w*)\s*$""").find(text)?.groupValues?.get(1)
        }
        val pages = mutableListOf<AppPage>()
        fun add(path: String, file: String, component: String?) {
            if (component == null || component == "Navigate" || "*" in path) return
            pages += AppPage(path, words(component.removeSuffix("Page")), locate(file, component)?.let { all(it, mutableSetOf()) }.orEmpty())
        }

        fun walk(file: String, open: Int, above: String) {
            val code = sources.getValue(file)
            for (part in code.parts(open)) {
                val start = code.firstNonBlank(part)?.takeIf { code.bare[it] == '{' } ?: continue
                val fields = code.fields(start)
                val own = fields["path"]?.let { place -> string(code, place, sources.values) ?: run { skipped += code.text.substring(place).trim(); null } ?: continue }
                val path = join(above, own.orEmpty())
                val children = fields["children"]?.let { code.firstNonBlank(it) }?.takeIf { code.bare[it] == '[' }
                if (children != null) walk(file, children, path)
                else add(path, file, fields["element"]?.let { shown(code, it) } ?: fields["Component"]?.let { code.text.substring(it).trim() })
            }
        }
        for ((file, code) in sources) {
            routes(code, null).forEach { walk(file, it, "") }
            val above = ArrayDeque<String>()
            for (tag in Regex("""<Route\b|</Route>""").findAll(code.bare)) {
                if (tag.value == "</Route>") { above.removeLastOrNull(); continue }
                val end = tagEnd(code.bare, tag.range.last)
                val text = code.text.substring(tag.range.first, end)
                val closed = text.trimEnd().endsWith("/")
                val given = Regex("""\bpath\s*=\s*(\{)?""").find(code.bare.substring(tag.range.first, end))?.let { match ->
                    val at = tag.range.first + match.range.last + 1
                    (if (match.groups[1] == null) code.stringAt(at) else string(code, at..maxOf(at, code.close(at - 1) - 1), sources.values)) ?: run { skipped += code.text.substring(at, minOf(at + 40, end)).substringBefore('}').trim(); if (!closed) above += above.lastOrNull().orEmpty(); null } ?: continue
                }
                val path = join(above.lastOrNull().orEmpty(), given.orEmpty())
                if (closed) add(path, file, Regex("""\b(?:element|component|Component)\s*=\s*(\{)""").find(code.bare.substring(tag.range.first, end))?.let { val open = tag.range.first + it.range.last; shown(code, open + 1..code.close(open) - 1) }) else above += path
            }
        }
        if (pages.isEmpty()) for ((file, code) in sources) {
            // Without a router the application is one page.
            val root = Regex("""\.render\s*\(""").find(code.bare)?.takeIf { "createRoot" in code.bare || "ReactDOM" in code.bare } ?: continue
            val shown = Regex("""<([A-Z]\w*)""").findAll(code.text.substring(root.range.last, code.close(root.range.last))).map { it.groupValues[1] }.filter { it !in setOf("StrictMode", "React", "Provider", "BrowserRouter") }
            shown.firstOrNull()?.let { add("/", file, it) }
        }
        return pages.distinctBy { it.path }.sortedBy { it.path }
    }

    /** The place of the `>` that ends the tag, past any `=>` and `>` inside braces. */
    private fun tagEnd(bare: String, from: Int): Int {
        var depth = 0
        for (i in from until bare.length) when (bare[i]) { '{' -> depth++; '}' -> depth--; '>' -> if (depth == 0) return i }
        return bare.length
    }
}
