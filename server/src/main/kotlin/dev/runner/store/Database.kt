package dev.runner.store

import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.ResultSet
import kotlin.io.path.createParentDirectories

/** One connection, used by one thread at a time. The SQL must also work in PostgreSQL. */
class Database(file: Path) : AutoCloseable {
    private val connection: Connection

    init {
        file.createParentDirectories()
        connection = DriverManager.getConnection("jdbc:sqlite:$file")
        connection.createStatement().use { it.execute("PRAGMA journal_mode=WAL"); it.execute("PRAGMA foreign_keys=ON") }
        migrate()
    }

    @Synchronized fun <T> query(sql: String, vararg values: Any?, read: (ResultSet) -> T): List<T> =
        connection.prepareStatement(sql).use { statement ->
            statement.bind(values)
            statement.executeQuery().use { rows -> buildList { while (rows.next()) add(read(rows)) } }
        }

    @Synchronized fun update(sql: String, vararg values: Any?): Int = connection.prepareStatement(sql).use { it.bind(values); it.executeUpdate() }

    @Synchronized fun updateMany(sql: String, rows: List<List<Any?>>) {
        if (rows.isEmpty()) return
        connection.prepareStatement(sql).use { statement ->
            for (row in rows) { statement.bind(row.toTypedArray()); statement.addBatch() }
            statement.executeBatch()
        }
    }

    @Synchronized fun <T> transaction(block: () -> T): T {
        if (!connection.autoCommit) return block()
        connection.autoCommit = false
        try {
            return block().also { connection.commit() }
        } catch (e: Throwable) {
            connection.rollback()
            throw e
        } finally {
            connection.autoCommit = true
        }
    }

    @Synchronized override fun close() = connection.close()

    private fun PreparedStatement.bind(values: Array<out Any?>) = values.forEachIndexed { i, value -> setObject(i + 1, value) }

    private fun migrate() {
        update("CREATE TABLE IF NOT EXISTS schema_version (version INTEGER NOT NULL)")
        val done = query("SELECT COALESCE(MAX(version), 0) FROM schema_version") { it.getInt(1) }.single()
        MIGRATIONS.forEachIndexed { i, name ->
            if (i + 1 > done) transaction {
                val script = checkNotNull(javaClass.getResource("/db/$name")).readText()
                script.split(';').map { it.trim() }.filter { it.isNotEmpty() }.forEach { update(it) }
                update("INSERT INTO schema_version (version) VALUES (?)", i + 1)
            }
        }
    }

    private companion object { val MIGRATIONS = listOf("001_init.sql", "002_reports.sql", "003_targets.sql", "004_removed_projects.sql", "005_max_failures.sql") }
}
