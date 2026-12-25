package dev.runner.evidence

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import java.io.IOException
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/** Reads what a test did from Playwright's trace. The format is Playwright's own, so anything unknown is skipped. */
object TraceReader {
    /** A small archive can hold a lot, and Runner has little memory. Longer lines are pictures of the page, of which only the start is needed. */
    private const val LONGEST_LINE = 1_000_000
    private const val MOST = 400_000_000L
    private val KEPT = setOf("context-options", "before", "after", "console", "event")
    private val SHOWN = Regex(""""frameUrl"\s*:\s*"(https?:[^"\\]+)"""")

    fun read(file: Path): Evidence? = try {
        ZipFile(file.toFile()).use { zip ->
            var budget = MOST
            var shown: String? = null
            fun lines(entry: ZipEntry, use: (String) -> Unit) = zip.getInputStream(entry).bufferedReader().use { reader ->
                val line = StringBuilder()
                val buffer = CharArray(65_536)
                while (true) {
                    val n = reader.read(buffer)
                    if (n < 0) break
                    budget -= n
                    if (budget < 0) throw IOException("The trace is too large.")
                    var from = 0
                    while (from < n) {
                        val end = (from until n).firstOrNull { buffer[it] == '\n' } ?: n
                        if (line.length < LONGEST_LINE) line.appendRange(buffer, from, minOf(end, from + LONGEST_LINE - line.length))
                        if (end < n) { use(line.toString()); line.setLength(0) }
                        from = end + 1
                    }
                }
                if (line.isNotEmpty()) use(line.toString())
            }
            fun events(entry: ZipEntry) = buildList {
                lines(entry) { line ->
                    // Pictures of the page say which page it was. The rest of them is not needed.
                    if ("\"frame-snapshot\"" in line.take(100)) { if ("\"isMainFrame\":false" !in line) SHOWN.find(line)?.let { shown = it.groupValues[1] } }
                    else parse(line)?.takeIf { it.text("type") in KEPT }?.let(::add)
                }
            }
            val entries = zip.entries().asSequence().filter { '/' !in it.name }.sortedBy { it.name }.toList()
            val test = entries.filter { it.name == "test.trace" }.flatMap(::events)
            val library = entries.filter { it.name.endsWith(".trace") && it.name != "test.trace" }.flatMap(::events)
            val network = buildList { for (entry in entries) if (entry.name.endsWith(".network")) lines(entry) { line -> parse(line)?.let(::add) } }
            evidence(test, library, network, shown)
        }
    } catch (_: IOException) {
        null
    }

    private fun parse(line: String): JsonObject? = runCatching { Json.parseToJsonElement(line).jsonObject }.getOrNull()

    private fun evidence(test: List<JsonObject>, library: List<JsonObject>, network: List<JsonObject>, shown: String?): Evidence {
        val context = library.filter { it.text("type") == "context-options" }.firstOrNull { !it.text("browserName").isNullOrEmpty() }
        val options = context?.obj("options")
        val requests = network.mapNotNull { it.obj("snapshot") }
        val agent = requests.firstNotNullOfOrNull { request ->
            (request.obj("request")?.get("headers") as? JsonArray)?.map { it.jsonObject }?.firstOrNull { it.text("name").equals("user-agent", ignoreCase = true) }?.text("value")
        }
        val loads = loads(library)
        val failed = requests.filter { it.text("_resourceType") !in IGNORED && !it.obj("request")?.text("url").orEmpty().endsWith("/favicon.ico") }.mapNotNull(::failed)
        val api = requests.filter { it.text("_resourceType") in API }
        return Evidence(
            browser = browser(context?.text("channel") ?: context?.text("browserName"), agent),
            platform = context?.text("platform")?.let { PLATFORMS[it] ?: it },
            viewport = options?.obj("viewport")?.let { "${it.int("width")} × ${it.int("height")}" },
            url = shown?.let(::withoutSecrets) ?: loads.lastOrNull()?.url,
            steps = steps(test),
            pages = loads,
            requests = RequestCount(requests.size, api.size, api.sumOf { it.number("time")?.coerceAtLeast(0.0) ?: 0.0 }),
            failedRequests = failed.distinctBy { listOf(it.method, it.url, it.status) }.take(20),
            console = library.filter { it.text("type") == "console" && it.text("messageType") == "error" }.mapNotNull { it.text("text") }
                .plus(library.filter { it.text("type") == "event" && it.text("method") == "pageError" }.mapNotNull { it.obj("params")?.obj("error")?.obj("error")?.text("message") })
                .map(::withoutSecrets).distinct().take(20),
            source = "trace",
        )
    }

    /** How long `goto` and `reload` took, which is until the page had loaded. */
    private fun loads(library: List<JsonObject>): List<PageLoad> {
        val ends = library.filter { it.text("type") == "after" && it.obj("error") == null }.associate { it.text("callId") to it.number("endTime") }
        return library.filter { it.text("type") == "before" && it.text("method") in setOf("goto", "reload") }.mapNotNull { call ->
            val end = ends[call.text("callId")] ?: return@mapNotNull null
            val url = call.obj("params")?.text("url") ?: return@mapNotNull null
            PageLoad(withoutSecrets(url), end - (call.number("startTime") ?: return@mapNotNull null))
        }
    }

    private fun failed(request: JsonObject): FailedRequest? {
        val asked = request.obj("request") ?: return null
        val answer = request.obj("response")
        val status = answer?.int("status")?.takeIf { it > 0 }
        val error = answer?.text("_failureText")
        // The browser drops requests of a page that is left.
        if (error == "net::ERR_ABORTED" || (status ?: 0) in 1..399 || (status == null && error == null)) return null
        return FailedRequest(asked.text("method") ?: "GET", withoutSecrets(asked.text("url").orEmpty()), status, error ?: answer.text("statusText")?.ifEmpty { null }, request.number("time"))
    }

    private fun steps(test: List<JsonObject>): List<Step> {
        val calls = test.filter { it.text("type") == "before" }.associateBy { it.text("callId") }
        val ends = test.filter { it.text("type") == "after" }.associateBy { it.text("callId") }
        fun above(call: JsonObject) = generateSequence(call) { calls[it.text("parentId")] }.drop(1)
        return calls.values.filter { call ->
            call.text("method") in setOf("pw:api", "expect", "test.step") && call.text("group") == null && title(call) !in PREPARATION &&
                above(call).none { it.text("method") == "test.step" || it.text("title") in setOf("After Hooks", "Worker Cleanup") }
        }.map { call ->
            val end = ends[call.text("callId")]
            Step(StepText.of(title(call), call.text("subtitle"), call.obj("params")), end?.number("endTime")?.minus(call.number("startTime") ?: 0.0), end?.obj("error") != null)
        }
    }
    private fun title(call: JsonObject) = call.text("title") ?: call.text("apiName").orEmpty()

    private fun browser(name: String?, agent: String?): String? {
        val version = agent?.let { Regex("""(?:HeadlessChrome|Edg|Chrome|Firefox|Version)/([\d.]+)""").find(it)?.groupValues?.get(1)?.substringBefore(".0.0") }
        val shown = when (name) { null -> return null; "chrome" -> "Chrome"; "msedge" -> "Edge"; "webkit" -> "WebKit"; else -> name.replaceFirstChar(Char::uppercase) }
        return listOfNotNull(shown, version).joinToString(" ")
    }

    private val API = setOf("fetch", "xhr")
    private val IGNORED = setOf("image", "font", "media", "ping")
    private val PLATFORMS = mapOf("darwin" to "macOS", "linux" to "Linux", "win32" to "Windows")
    private val PREPARATION = setOf("Launch browser", "Create context", "Create page", "Close context", "Close page", "Close browser", "browserType.launch", "browser.newContext", "browserContext.newPage")
}

/** Turns a call into a sentence that a person can follow. */
object StepText {
    /** Parts of names of fields whose value nobody should read, also in some other languages. */
    const val PRIVATE_NAMES = "pass|pwd|secret|token|otp|cvv|cvc|card|iban|pesel|\\bpin\\b|passwort|kennwort|contrase|senha|mot de passe|парол|секрет|hasł|haslo|code|код"
    private val PRIVATE = Regex(PRIVATE_NAMES, RegexOption.IGNORE_CASE)

    fun of(title: String, target: String?, params: JsonObject?): String {
        val element = target?.let(::element).orEmpty()
        return when {
            title == "Navigate" || title.startsWith("page.goto") -> "Open ${withoutSecrets(params?.text("url") ?: target.orEmpty())}"
            title.startsWith("Fill") || title.startsWith("Type") || title.startsWith("Press sequentially") ->
                "Enter ${if (PRIVATE.containsMatchIn(target.orEmpty())) "•••" else "\"${params?.text("value") ?: params?.text("text").orEmpty()}\""} in $element"
            title.startsWith("Press") -> "Press ${params?.text("key") ?: "a key"} in $element"
            title.startsWith("Expect") -> "Check that $element ${expectation(title, params)}".replace(Regex(" {2,}"), " ").trim()
            else -> "$title $element".trim()
        }.let(::withoutSecrets)
    }

    private fun expectation(title: String, params: JsonObject?): String {
        val matcher = Regex("\"(?:not\\.)?(\\w+)\"").find(title)?.groupValues?.get(1).orEmpty()
        val words = matcher.replace(Regex("([A-Z])")) { " " + it.value.lowercase() }.replace(Regex("^to have "), "has ").replace(Regex("^to be "), "is ").replace(Regex("^to "), "")
        val negated = if ("\"not." in title) "does not match: " else ""
        return negated + words + (params?.text("expected")?.let { " \"$it\"" } ?: "")
    }

    /** `getByRole('button', { name: 'Save' })` becomes `the button "Save"`. */
    fun element(locator: String): String {
        fun first(rule: String) = Regex(rule).findAll(locator).lastOrNull()?.groupValues
        first("""getByRole\('(\w+)'(?:, \{.*?name: ['/](.+?)['/])?""")?.let { (_, role, name) -> return if (name.isEmpty()) "the $role" else "the $role \"$name\"" }
        first("""getBy(Label|Placeholder|Text|TestId|AltText|Title)\('(.+?)'""")?.let { (_, kind, name) -> return if (kind == "Text") "the text \"$name\"" else "\"$name\"" }
        return locator
    }
}

internal fun JsonObject.obj(name: String) = get(name) as? JsonObject
internal fun JsonObject.text(name: String) = (get(name) as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.number(name: String) = (get(name) as? JsonPrimitive)?.doubleOrNull
internal fun JsonObject.int(name: String) = (get(name) as? JsonPrimitive)?.intOrNull
