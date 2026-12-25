package dev.runner.config

import java.security.MessageDigest

/** Every command of the file with the place it stands in. */
private fun ProjectConfig.placedCommands(): List<Pair<String, String>> =
    folders.flatMap { (key, f) -> listOf("build" to f.build, "install" to f.install, "run" to f.run).map { "folders.$key.${it.first}" to it.second } }
        .plus(environments.flatMap { (key, e) -> listOf("start" to e.start, "stop" to e.stop).map { "environments.$key.${it.first}" to it.second } })
        .mapNotNull { (place, command) -> command?.let { place to it } }

fun ProjectConfig.commands(): List<String> = placedCommands().map { it.second }.distinct()

/** Changes with any command, so that the user sees a new one before it runs. */
fun ProjectConfig.commandsHash(): String = sha256(placedCommands().sortedBy { it.first }.joinToString("\u0000") { "${it.first}\u0001${it.second}" })

fun sha256(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
