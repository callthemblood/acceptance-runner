package dev.runner.evidence

import kotlinx.serialization.Serializable

/** What is known about one test besides its result. Every part may be missing. */
@Serializable
data class Evidence(
    val browser: String? = null,
    val platform: String? = null,
    val viewport: String? = null,
    /** The page that was open at the end. */
    val url: String? = null,
    val steps: List<Step> = emptyList(),
    val pages: List<PageLoad> = emptyList(),
    val requests: RequestCount = RequestCount(),
    val failedRequests: List<FailedRequest> = emptyList(),
    val console: List<String> = emptyList(),
    /** Where the steps come from: `trace`, `test` (written by the tests) or `code`. */
    val source: String? = null,
)

@Serializable data class Step(val text: String, val ms: Double? = null, val failed: Boolean = false)
@Serializable data class PageLoad(val url: String, val ms: Double)
/** [apiMs] is the total time of the [api] requests that the page's code sent. */
@Serializable data class RequestCount(val all: Int = 0, val api: Int = 0, val apiMs: Double = 0.0)
/** [status] is null when there was no answer; then [error] says why. */
@Serializable data class FailedRequest(val method: String, val url: String, val status: Int? = null, val error: String? = null, val ms: Double? = null) {
    /** The server or the connection failed. A 4xx may be what the test wanted. */
    val isBroken get() = status == null || status >= 500
}

enum class FailureKind { NETWORK, ELEMENT, TIMEOUT, ASSERTION, BROWSER, OTHER;
    companion object {
        private val RULES = listOf(
            BROWSER to """session (deleted|not created)|browser has (been )?closed|Target (page|closed)|DevToolsActivePort|page crashed|invalid session id""",
            NETWORK to """net::ERR_|ECONNREFUSED|ECONNRESET|ENOTFOUND|UnknownHostException|Connection refused|SocketTimeoutException|\b(HTTP|status|code):? ?5\d\d\b""",
            ELEMENT to """no such element|NoSuchElement|element\(s\) not found|StaleElement|not (visible|clickable|interactable|attached)|click intercepted|waiting for (locator|selector|getBy)""",
            TIMEOUT to """time ?out|timed out""",
            ASSERTION to """Assertion|expect\(|expected|Expecting|to be equal""",
        ).map { (kind, rule) -> kind to Regex(rule, RegexOption.IGNORE_CASE) }

        fun of(cause: String?, details: String?, evidence: Evidence?): FailureKind {
            val text = cause.orEmpty() + "\n" + details.orEmpty().lineSequence().take(25).joinToString("\n")
            val byText = RULES.firstOrNull { it.second.containsMatchIn(text) }?.first ?: OTHER
            // The page usually fails on an element or a text, but the reason was a request that broke before it.
            return if (byText != BROWSER && evidence?.failedRequests?.any { it.isBroken } == true) NETWORK else byText
        }
    }
}

/** What the test wanted and what it got, as far as the error says so. */
data class Outcome(val expected: String?, val actual: String?) {
    companion object {
        private val PAIRS = listOf(
            Regex("""expected:\s*<(.*?)>\s*but was:\s*<(.*?)>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)),
            Regex("""Expected(?: \w+)?:\s*(.+?)\r?\n\s*Received(?: \w+)?:\s*(.+)"""),
            Regex("""Expecting(?: actual)?:\s*(.+?)\s+to (?:be equal to|contain):?\s*(.+?)(?:\n|$)""", RegexOption.DOT_MATCHES_ALL),
            Regex("""expected \[(.*?)] but found \[(.*?)]"""),
        )
        fun of(cause: String?, details: String?): Outcome {
            val text = cause.orEmpty() + "\n" + details.orEmpty()
            PAIRS.forEachIndexed { i, rule ->
                rule.find(text)?.let { match ->
                    val (first, second) = match.destructured
                    return if (i == 2) Outcome(second.trim(), first.trim()) else Outcome(first.trim(), second.trim())
                }
            }
            val expected = Regex("""(?m)^\s*Expected(?: \w+)?:\s*(.+)$""").find(text)?.groupValues?.get(1)?.trim()
            val missing = Regex("""element\(s\) not found|no such element[^\n]*""", RegexOption.IGNORE_CASE).find(text)?.value
            return Outcome(expected, missing?.let { "The element was not found" })
        }
    }
}

private val SECRET_PARAMETER = Regex("""([?&#][^=&#\s]*(?:token|key|secret|password|code|session|auth|signature)[^=&#\s]*=)[^&#\s"'<>)]*""", RegexOption.IGNORE_CASE)
private val SIGN_IN = Regex("""([a-z][a-z+]*://)[^/@?\s"']*@""", RegexOption.IGNORE_CASE)
/** An address, or a text with addresses, without what may open someone's account. */
fun withoutSecrets(text: String): String = text.replace(SECRET_PARAMETER, "$1***").replace(SIGN_IN, "$1")
