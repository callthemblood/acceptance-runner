package dev.runner.store

import kotlinx.serialization.Serializable
import java.nio.file.Path
import java.time.Instant

@Serializable data class Project(val id: Long, val name: String, val configPath: String)

class ProjectStore(private val db: Database) {
    /** Returns the project that is already there when the file was added before. */
    fun add(configPath: Path, name: String): Project = db.transaction {
        val path = configPath.toString()
        val known = db.query("SELECT id FROM projects WHERE config_path = ?", path) { it.getLong(1) }.singleOrNull()
        if (known != null) db.update("UPDATE projects SET removed = 0 WHERE id = ?", known)
        list().firstOrNull { it.id == known } ?: run {
            val id = db.query("SELECT COALESCE(MAX(id), 0) + 1 FROM projects") { it.getLong(1) }.single()
            db.update("INSERT INTO projects (id, name, config_path) VALUES (?, ?, ?)", id, name, path)
            Project(id, name, path)
        }
    }

    fun list(): List<Project> = db.query("SELECT id, name, config_path FROM projects WHERE removed = 0 ORDER BY id") { Project(it.getLong(1), it.getString(2), it.getString(3)) }
    fun get(id: Long): Project? = list().firstOrNull { it.id == id }
    /** Takes the project off the list. Its file and its runs stay, and adding the file again brings it back. */
    fun remove(id: Long) { db.update("UPDATE projects SET removed = 1 WHERE id = ?", id) }
    fun rename(id: Long, name: String) { db.update("UPDATE projects SET name = ? WHERE id = ?", name, id) }

    /** The hash of the commands the user has allowed to run. */
    fun approvedCommands(id: Long): String? = db.query("SELECT approved_commands FROM projects WHERE id = ?", id) { it.getString(1) }.singleOrNull()
    fun approve(id: Long, hash: String) { db.update("UPDATE projects SET approved_commands = ? WHERE id = ?", hash, id) }

    /** When a saved run last started by its schedule. */
    fun presetStart(id: Long, preset: String): Instant? =
        db.query("SELECT started_at FROM preset_starts WHERE project_id = ? AND preset = ?", id, preset) { Instant.ofEpochMilli(it.getLong(1)) }.singleOrNull()
    fun presetStarted(id: Long, preset: String, at: Instant) = db.transaction {
        db.update("DELETE FROM preset_starts WHERE project_id = ? AND preset = ?", id, preset)
        db.update("INSERT INTO preset_starts (project_id, preset, started_at) VALUES (?, ?, ?)", id, preset, at.toEpochMilli())
    }

    /** Forgets the starts of all others. */
    fun keepPresetStarts(id: Long, presets: List<String>) = db.transaction {
        for (old in db.query("SELECT preset FROM preset_starts WHERE project_id = ?", id) { it.getString(1) } - presets.toSet()) db.update("DELETE FROM preset_starts WHERE project_id = ? AND preset = ?", id, old)
    }

    /** The last coverage scan, as JSON. */
    fun coverage(id: Long): String? = db.query("SELECT data FROM coverage WHERE project_id = ?", id) { it.getString(1) }.singleOrNull()
    fun saveCoverage(id: Long, data: String) = db.transaction {
        db.update("DELETE FROM coverage WHERE project_id = ?", id)
        db.update("INSERT INTO coverage (project_id, data) VALUES (?, ?)", id, data)
    }
}
