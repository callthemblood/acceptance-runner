package dev.runner.config

import java.security.MessageDigest

/** Every command of the file with the place it stands in. */
private fun ProjectConfig.placedCommands(): List<Pair<String, String>> =
    folders.flatMap { (key, f) -> listOf("build" to f.build, "install" to f.install, "before" to f.before, "run" to f.run, "after" to f.after).map { "folders.$key.${it.first}" to it.second } + placed("folders.$key", f.env) }
        .plus(environments.flatMap { (key, e) -> placed("environments.$key", e) + e.services.flatMap { (name, s) -> placed("environments.$key.services.$name", s) } })
        .plus(placed("project", env))
        .mapNotNull { (place, command) -> command?.let { place to it } }

private fun placed(at: String, e: EnvironmentConfig) = listOf("$at.start" to e.start, "$at.stop" to e.stop) + placed(at, e.env)
/** A variable such as PATH decides what a command does, so it is approved like one. */
private fun placed(at: String, env: Map<String, String>) = env.map { (name, value) -> "$at.env.$name" to "$name=$value" }

fun ProjectConfig.commands(): List<String> = placedCommands().map { it.second }.distinct()

/** Changes with any command, so that the user sees a new one before it runs. */
fun ProjectConfig.commandsHash(): String = sha256(placedCommands().sortedBy { it.first }.joinToString("\u0000") { "${it.first}\u0001${it.second}" })

fun sha256(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
