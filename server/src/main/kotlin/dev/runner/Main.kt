package dev.runner

import dev.runner.api.runner
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.createDirectories
import kotlin.system.exitProcess
import kotlin.time.Duration.Companion.days

/** Kept here because an unreachable lock is released. */
private lateinit var lock: FileLock

fun main(args: Array<String>) {
    val port = System.getenv("RUNNER_PORT")?.let { it.toIntOrNull() ?: stop("RUNNER_PORT must be a number.") } ?: 7070
    val home = (System.getenv("RUNNER_HOME")?.let(Path::of) ?: Path.of(System.getProperty("user.home"), ".runner")).toAbsolutePath().normalize()
    home.createDirectories()
    // Logs and working copies may hold private code.
    runCatching { Files.setPosixFilePermissions(home, PosixFilePermissions.fromString("rwx------")) }
    // Two Runners on one folder would both take runs from the queue. The lock ends with the process.
    lock = FileChannel.open(home.resolve("runner.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE).tryLock() ?: stop("Runner is already running with the folder $home.")
    try { ServerSocket(port, 1, InetAddress.getByName("127.0.0.1")).close() } catch (_: IOException) { stop("Port $port is already in use. Choose another one with RUNNER_PORT.") }

    val app = App(home)
    val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    // The run itself is marked as interrupted on the next start.
    Runtime.getRuntime().addShutdownHook(Thread { app.processes.stopAll() })
    embeddedServer(CIO, port = port, host = "127.0.0.1") { runner(app, port) }.start()
    app.queue.start(scope)
    scope.launch(Dispatchers.IO) { while (true) { app.retention.clean(); delay(1.days) } }

    val address = "http://127.0.0.1:$port"
    println("Runner is ready at $address. Press Ctrl+C to stop it.")
    if ("--no-open" !in args) openBrowser(address)
    Thread.currentThread().join()
}

private fun stop(message: String): Nothing { System.err.println(message); exitProcess(1) }

private fun openBrowser(address: String) {
    val program = if (System.getProperty("os.name").startsWith("Mac")) "open" else "xdg-open"
    try { ProcessBuilder(program, address).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start() } catch (_: IOException) { /* the address is on the screen */ }
}
