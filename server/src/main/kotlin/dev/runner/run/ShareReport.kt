package dev.runner.run

import dev.runner.store.Counts
import dev.runner.tests.TestStatus
import java.nio.file.Path
import java.util.Base64
import kotlin.io.path.extension
import kotlin.io.path.fileSize
import kotlin.io.path.isRegularFile
import kotlin.io.path.readBytes

/** The report as one HTML file that can be sent to someone without Runner. It has no scripts and loads nothing. */
fun shareReport(project: String, run: Run, results: List<LabeledResult>, stats: RunStats?, bugs: BugReport?, changes: Changes?, files: Path): String {
    val c = Counts(
        results.count { it.result.status == TestStatus.PASSED }, results.count { it.label == FailureLabel.NEW }, results.count { it.label == FailureLabel.KNOWN },
        results.count { it.label == FailureLabel.FLAKY }, results.count { it.result.status == TestStatus.SKIPPED },
    )
    fun time(seconds: Double) = when { seconds < 1 -> "${(seconds * 1000).toInt()} ms"; seconds < 60 -> "%.1f s".format(java.util.Locale.ROOT, seconds); else -> "${(seconds / 60).toInt()} min ${(seconds % 60).toInt()} s" }
    var pictures = 20_000_000L
    fun picture(path: String): String {
        val file = files.resolve(path).normalize()
        val type = when (file.extension.lowercase()) { "png" -> "png"; "jpg", "jpeg" -> "jpeg"; "webp" -> "webp"; else -> return "" }
        if (!file.isRegularFile() || !isBelow(file, files) || file.fileSize() > pictures) return ""
        pictures -= file.fileSize()
        return "<img alt=\"Screenshot\" src=\"data:image/$type;base64,${Base64.getEncoder().encodeToString(file.readBytes())}\">"
    }
    return buildString {
        fun tile(name: String, value: String, note: String = "", tone: String = "") { append("<div class=\"tile $tone\"><span>${esc(name)}</span><b>${esc(value)}</b><small>${esc(note)}</small></div>") }
        append("<!doctype html><html lang=en><meta charset=utf-8><meta name=viewport content=\"width=device-width\"><title>${esc(project)}, run ${run.id}</title><style>$STYLE</style><body>")
        append("<h1>${esc(project)}, run ${run.id} <em class=${if (run.status == RunStatus.PASSED) "good" else "bad"}>${run.status.name.lowercase().replaceFirstChar(Char::uppercase)}</em></h1>")
        append("<p>${esc(listOfNotNull(run.reason, run.createdAt.toString().take(16).replace('T', ' ') + " UTC", run.environment?.let { "Environment: $it" }, run.target?.let { "On: $it" }).joinToString(" · "))}</p>")
        append("<p>${run.refs.joinToString("<br>") { "${esc(it.folder)}: ${esc(it.branch)} <code>${it.sha?.take(10).orEmpty()}</code>" }}</p><div class=tiles>")
        tile("Passed", "${c.passed}", "of ${results.size}", "good"); tile("New failures", "${c.new}", "", if (c.new > 0) "bad" else ""); tile("Known and flaky", "${c.known + c.flaky}"); tile("Skipped", "${c.skipped}")
        stats?.let { s -> tile("Average test", time(s.averageSeconds), "slowest ${time(s.maxSeconds)}"); s.pages?.let { tile("Average page load", time(it.averageMs / 1000), "slowest ${time(it.maxMs / 1000)}") } ?: tile("Whole run", time(s.wallSeconds ?: 0.0)) }
        append("</div>")
        if (bugs != null) {
            append("<h2>Failures</h2>")
            for (f in bugs.failures) {
                append("<article><h3>${esc(f.test)}</h3><p class=bad>${esc(f.cause)}</p>")
                if (f.steps.isNotEmpty()) append("<ol>${f.steps.joinToString("") { "<li>${esc(it)}" }}</ol>")
                if (f.alsoIn.isNotEmpty()) append("<p><b>Also fails:</b> ${f.alsoIn.joinToString(", ", transform = ::esc)}</p>")
                append("<p><b>Expected:</b> ${esc(f.expected)}<br><b>Actual:</b> ${esc(f.actual)}</p>")
                if (f.requests.isNotEmpty()) append("<p>${f.requests.take(5).joinToString("<br>") { "<code>${esc("${it.method} ${it.url} → ${listOfNotNull(it.status, it.error).joinToString(" ")}")}</code>" }}</p>")
                f.attachments.map(::picture).filter { it.isNotEmpty() }.take(2).forEach(::append)
                append("</article>")
            }
        }
        val commits = changes?.folders.orEmpty().filter { it.commits.isNotEmpty() }
        if (commits.isNotEmpty() && run.status != RunStatus.PASSED) {
            append("<h2>Commits since run ${changes!!.since}, the last that passed</h2>")
            for (folder in commits) append("<h3>${esc(folder.folder)}</h3><ul>${folder.commits.joinToString("") { "<li><code>${it.sha.take(8)}</code> ${esc(it.title)}, ${esc(it.author)}" }}</ul>")
        }
        append("<h2>All tests</h2><table>")
        for ((r, label) in results.sortedBy { it.result.status != TestStatus.FAILED }) {
            val (text, tone) = when (r.status) { TestStatus.PASSED -> "Passed" to "good"; TestStatus.SKIPPED -> "Skipped" to ""; TestStatus.FAILED -> when (label) { FailureLabel.KNOWN -> "Known" to "known"; FailureLabel.FLAKY -> "Flaky" to "known"; else -> "Failed" to "bad" } }
            append("<tr><td>${esc(r.name)}<td class=\"$tone\">$text<td>${time(r.seconds)}")
        }
        append("</table></body></html>")
    }
}

private fun esc(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
private const val STYLE = "body{font:15px/1.5 system-ui,sans-serif;background:#1a1d21;color:#d6dae0;max-width:1080px;margin:0 auto;padding:32px}h1,h2,h3,b{color:#eceef1}h1{font-size:26px}h2{font-size:19px;margin-top:36px}h3{font-size:15px;margin:0;overflow-wrap:anywhere}" +
    "em{font-style:normal;font-size:16px}.good,.good b{color:#93d9b1}.bad,.bad b{color:#f0937e}.known{color:#f0bd80}code{font:13px ui-monospace,Menlo,monospace;overflow-wrap:anywhere}.tiles{display:grid;grid-template-columns:repeat(auto-fit,minmax(150px,1fr));gap:10px}" +
    ".tile{background:#23282d;border:1px solid #343a42;border-radius:8px;padding:12px 14px;display:flex;flex-direction:column}.tile b{font-size:24px}.tile span,.tile small{color:#a3aab5;min-height:20px}article{background:#23282d;border:1px solid #343a42;border-radius:8px;padding:16px;margin:12px 0}" +
    "img{max-width:100%;border:1px solid #343a42;border-radius:6px;margin-top:8px}table{width:100%;border-collapse:collapse}td{padding:7px 10px 7px 0;border-bottom:1px solid #343a42;overflow-wrap:anywhere}td:last-child{text-align:right;white-space:nowrap}"
