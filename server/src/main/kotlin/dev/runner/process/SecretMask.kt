package dev.runner.process

/** Replaces secret values with `***`. Values shorter than four characters are left alone: masking them would hide ordinary text. */
class SecretMask(values: Collection<String>) {
    private val values = values.flatMap { it.lines() }.map { it.trim() }.filter { it.length >= 4 }.distinct().sortedByDescending { it.length }

    fun apply(line: String): String = values.fold(line) { text, value -> text.replace(value, "***") }
}
