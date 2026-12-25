package dev.runner.env

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Runner keeps its containers apart from the user's own with a Compose project name.
 * This finds what would get around that name.
 */
internal object ComposeGuard {
    private val CALL = Regex("""\bdocker(?:-|\s+)compose\b([^|;&]*)""")
    private val SUBCOMMAND = Regex("""\s(up|start|create|run|down|stop|rm)(\s|$)""")
    private val PROJECT_NAME = Regex("""\s(-p|--project-name)([=\s]|\w)|COMPOSE_PROJECT_NAME=""")

    /** Options between `docker compose` and `up`, such as `-f dev.yaml`. Null when the command does not call Compose directly. */
    fun options(command: String): String? {
        val rest = CALL.find(command)?.groupValues?.get(1) ?: return null
        return SUBCOMMAND.find(rest)?.let { rest.take(it.range.first).trim() }
    }

    fun setsProjectName(command: String): Boolean {
        if (Regex("COMPOSE_PROJECT_NAME=").containsMatchIn(command)) return true
        return CALL.findAll(command).any { call ->
            val rest = call.groupValues[1]
            PROJECT_NAME.containsMatchIn(rest.take(SUBCOMMAND.find(rest)?.range?.first ?: rest.length))
        }
    }

    /** Volumes that belong to every project on this computer, from the output of `docker compose config --format json`. */
    fun sharedVolumes(config: List<String>, project: String): List<String> {
        val json = config.dropWhile { !it.startsWith("{") }.joinToString("\n")
        val volumes = try {
            Json.parseToJsonElement(json).jsonObject["volumes"]?.jsonObject ?: return emptyList()
        } catch (_: SerializationException) {
            return emptyList()
        } catch (_: IllegalArgumentException) {
            return emptyList()
        }
        return volumes.values.mapNotNull { it as? kotlinx.serialization.json.JsonObject }
            .filter { it["external"]?.jsonPrimitive?.booleanOrNull != true }
            .mapNotNull { it["name"]?.jsonPrimitive?.content }.filter { !it.startsWith("${project}_") }
    }
}
