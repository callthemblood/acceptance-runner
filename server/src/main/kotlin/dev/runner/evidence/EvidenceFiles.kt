package dev.runner.evidence

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.fileSize
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText

/** Reads the files that tests write into `RUNNER_EVIDENCE_DIR`, one JSON file for each test. See the Selenium example. */
object EvidenceFiles {
    @Serializable private data class TestFile(val test: String, val evidence: Evidence)
    private val json = Json { ignoreUnknownKeys = true }

    /** Test name, as in the report, to its evidence. */
    fun read(folder: Path): Map<String, Evidence> {
        if (!folder.isDirectory()) return emptyMap()
        return folder.listDirectoryEntries().filter { it.extension == "json" && it.fileSize() < 5_000_000 }.sorted().mapNotNull { file ->
            try {
                json.decodeFromString<TestFile>(file.readText()).let { it.test to clean(it.evidence) }
            } catch (_: SerializationException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        }.toMap()
    }

    private fun clean(evidence: Evidence) = evidence.copy(
        url = evidence.url?.let(::withoutSecrets), pages = evidence.pages.map { it.copy(url = withoutSecrets(it.url)) },
        failedRequests = evidence.failedRequests.map { it.copy(url = withoutSecrets(it.url)) }.take(20), console = evidence.console.distinct().take(20), source = "test",
    )
}
