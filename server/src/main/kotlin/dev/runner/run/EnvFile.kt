package dev.runner.run

object EnvFile {
    private val LINE = Regex("""^\s*(?:export\s+)?([A-Za-z_][A-Za-z0-9_.]*)\s*=\s*(.*?)\s*$""")
    private val ORDINARY = Regex("""true|false|yes|no|null|none|test|dev|development|staging|production|local|localhost|debug|info|\d{1,5}""", RegexOption.IGNORE_CASE)
    private val PLAIN_ADDRESS = Regex("""https?://[^@?]*""")

    fun parse(text: String): Map<String, String> = text.lines().mapNotNull { line ->
        LINE.find(line)?.destructured?.let { (name, value) -> name to unquoted(value) }
    }.toMap()

    /** Values to hide in logs. Everyday ones, such as a port, stay visible: hiding them would make a log unreadable. */
    fun secretValues(settings: Map<String, String>): List<String> = settings.values.filter { !ORDINARY.matches(it) && !PLAIN_ADDRESS.matches(it) }

    private fun unquoted(value: String): String = when (value.firstOrNull()) {
        '\'' -> value.drop(1).substringBefore('\'')
        '"' -> Regex("""^"((?:[^"\\]|\\.)*)"""").find(value)?.groupValues?.get(1)?.replace("\\n", "\n")?.replace("\\\"", "\"") ?: value.drop(1)
        '#' -> ""
        else -> value.replace(Regex("""\s+#.*$"""), "")
    }
}
