package dev.runner.store

import java.io.IOException
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

/** Deletes logs and artifacts after a while, and working copies that a finished run left behind. Results stay. */
class Retention(private val home: Path, private val store: RunStore, private val keep: Duration = Duration.ofDays(30), private val clock: () -> Instant = Instant::now) {
    fun clean() {
        val limit = clock() - keep
        for ((folder, id) in numbered("runs")) {
            val finished = store.get(id)?.finishedAt ?: continue
            if (finished < limit && delete(folder)) store.forgetAttachments(id)
        }
        for ((folder, id) in numbered("work")) if (store.get(id)?.status?.isActive != true) delete(folder)
        // Left by a crash in the middle of a scan or of the first copy of a repository.
        for ((name, start) in listOf("work" to "scan-", "mirrors" to "new-")) {
            home.resolve(name).takeIf { it.isDirectory() }?.listDirectoryEntries("$start*").orEmpty().filter { it.getLastModifiedTime().toInstant() < clock() - Duration.ofDays(1) }.forEach(::delete)
        }
    }

    private fun numbered(name: String): List<Pair<Path, Long>> = home.resolve(name).takeIf { it.isDirectory() }?.listDirectoryEntries().orEmpty()
        .mapNotNull { path -> path.name.toLongOrNull()?.let { path to it } }
}

/** Links are removed, not followed. False when something could not be deleted, for example files a container made as root. */
@OptIn(ExperimentalPathApi::class)
fun delete(folder: Path): Boolean = try {
    folder.deleteRecursively()
    !folder.exists()
} catch (_: IOException) {
    false
}
