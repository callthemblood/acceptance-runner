package dev.runner.store

import kotlinx.serialization.Serializable
import java.nio.file.Path

@Serializable data class Project(val id: Long, val name: String, val configPath: String)

class ProjectStore(private val db: Database) {
    /** Returns the project that is already there when the file was added before. */
    fun add(configPath: Path, name: String): Project = db.transaction {
        val path = configPath.toString()
        list().firstOrNull { it.configPath == path } ?: run {
            val id = db.query("SELECT COALESCE(MAX(id), 0) + 1 FROM projects") { it.getLong(1) }.single()
            db.update("INSERT INTO projects (id, name, config_path) VALUES (?, ?, ?)", id, name, path)
            Project(id, name, path)
        }
    }

    fun list(): List<Project> = db.query("SELECT id, name, config_path FROM projects ORDER BY id") { Project(it.getLong(1), it.getString(2), it.getString(3)) }
    fun get(id: Long): Project? = list().firstOrNull { it.id == id }
    fun rename(id: Long, name: String) { db.update("UPDATE projects SET name = ? WHERE id = ?", name, id) }

    /** The hash of the commands the user has allowed to run. */
    fun approvedCommands(id: Long): String? = db.query("SELECT approved_commands FROM projects WHERE id = ?", id) { it.getString(1) }.singleOrNull()
    fun approve(id: Long, hash: String) { db.update("UPDATE projects SET approved_commands = ? WHERE id = ?", hash, id) }
}
