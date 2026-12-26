package dev.runner.run

import dev.runner.process.CommandSpec
import dev.runner.process.ProcessRunner
import dev.runner.process.RunningProcess
import dev.runner.process.SecretMask
import dev.runner.process.awaitOrStop
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.time.Duration.Companion.milliseconds

/** Opens traces in Playwright's own viewer. It is downloaded once, because it is not part of Runner. */
class TraceViewer(home: Path, private val processes: ProcessRunner) {
    private val folder = home.resolve("tools/playwright-$VERSION")
    private val program = folder.resolve("node_modules/playwright-core/cli.js")
    private val lock = Mutex()
    private var open: RunningProcess? = null

    suspend fun show(trace: Path) = lock.withLock {
        if (!program.exists()) {
            folder.createDirectories()
            run("npm install --prefix . --no-audit --no-fund --ignore-scripts playwright-core@$VERSION", "The trace viewer could not be downloaded")
        }
        open?.stop()
        val lines = CopyOnWriteArrayList<String>()
        val viewer = start(listOf("node", program.toString(), "show-trace", "--host", "127.0.0.1", "--port", "0", trace.toString())) { lines += it }
        // A mistake shows at once. Otherwise the viewer goes on until the next trace or the end of Runner.
        repeat(8) { delay(150.milliseconds); if (!viewer.isAlive) throw InvalidRequest("The trace could not be opened. ${lines.lastOrNull().orEmpty()}".trim()) }
        open = viewer
    }

    private suspend fun run(command: String, failure: String) {
        val lines = CopyOnWriteArrayList<String>()
        val code = try {
            processes.start(CommandSpec(command, folder), SecretMask(emptyList())) { lines += it }.awaitOrStop()
        } catch (e: IOException) { throw InvalidRequest("$failure: ${e.message}") }
        if (code != 0) throw InvalidRequest("$failure. Node.js and a connection are needed. ${lines.lastOrNull().orEmpty()}".trim())
    }

    private fun start(args: List<String>, onLine: (String) -> Unit): RunningProcess = try {
        processes.start(args, folder, emptyMap(), SecretMask(emptyList()), onLine)
    } catch (e: IOException) { throw InvalidRequest("The trace viewer needs Node.js: ${e.message}") }

    private companion object { const val VERSION = "1.66.1" }
}
