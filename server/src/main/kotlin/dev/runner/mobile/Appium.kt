package dev.runner.mobile

import dev.runner.process.CommandSpec
import dev.runner.process.ProcessRunner
import dev.runner.process.RunningProcess
import dev.runner.process.SecretMask
import dev.runner.process.awaitOrStop
import dev.runner.run.InvalidRequest
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.time.Duration.Companion.milliseconds

/** A running Appium server that belongs to one run. */
class AppiumServer(val url: String, private val process: RunningProcess) {
    suspend fun stop() { process.stop(); process.await() }
}

/** Starts Appium for a run. It is taken from the PATH, or from Runner's own folder when Runner installed it. */
class Appium(home: Path, private val tools: Tools, private val processes: ProcessRunner) {
    private val folder = home.resolve("tools/appium")
    private val own = folder.resolve("node_modules/.bin/appium")
    private val lock = Mutex()

    val program: Path? get() = tools.find("appium") ?: own.takeIf { it.exists() }
    private fun variables() = tools.variables() + if (program == own) mapOf("APPIUM_HOME" to folder.resolve("home").createDirectories().toString()) else emptyMap()

    suspend fun version(): String? = program?.let { tools.ask(it.toString(), "--version") }?.takeIf { it.ok }?.lines?.lastOrNull()?.trim()

    /** Names of installed drivers, such as `uiautomator2` and `xcuitest`. */
    suspend fun drivers(): Set<String> {
        val program = program ?: return emptySet()
        val lines = CopyOnWriteArrayList<String>()
        run(listOf(program.toString(), "driver", "list", "--installed", "--json")) { lines += it }
        return Regex(""""([\w-]+)"\s*:\s*\{""").findAll(lines.joinToString("\n")).map { it.groupValues[1] }.toSet()
    }

    /** Puts Appium with the drivers for this computer's devices into Runner's folder. Nothing else on the computer changes. */
    suspend fun install(): Unit = lock.withLock {
        folder.createDirectories()
        if (program == null) must("npm install --prefix . --no-audit --no-fund appium@$VERSION", "Appium could not be installed")
        val installed = drivers()
        val wanted = listOfNotNull("uiautomator2".takeIf { tools.androidHome != null }, "xcuitest".takeIf { tools.find("xcrun") != null }).ifEmpty { listOf("uiautomator2") }
        for (driver in wanted - installed) must("\"$program\" driver install $driver", "The driver $driver could not be installed")
    }

    private suspend fun must(command: String, failure: String) {
        val lines = CopyOnWriteArrayList<String>()
        val code = try {
            processes.start(CommandSpec(command, folder, variables()), SecretMask(emptyList())) { lines += it }.awaitOrStop()
        } catch (e: IOException) { throw InvalidRequest("$failure: ${e.message}") }
        if (code != 0) throw InvalidRequest("$failure. Node.js and a connection are needed. ${lines.lastOrNull { it.isNotBlank() }.orEmpty()}".trim())
    }
    private suspend fun run(args: List<String>, onLine: (String) -> Unit): Int = try {
        processes.start(args, folder.createDirectories(), variables(), SecretMask(emptyList()), onLine).awaitOrStop()
    } catch (_: IOException) { -1 }

    suspend fun start(onLine: (String) -> Unit): AppiumServer {
        val program = program ?: throw DeviceException("Appium was not found. Install it on the Check page of the project.")
        val port = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        val process = processes.start(listOf(program.toString(), "server", "--address", "127.0.0.1", "--port", "$port"), folder.createDirectories(), variables(), SecretMask(emptyList()), onLine)
        val server = AppiumServer("http://127.0.0.1:$port", process)
        try {
            repeat(240) {
                if (!process.isAlive) throw DeviceException("Appium stopped at once. The application log says why.")
                if (answers("${server.url}/status")) return server
                delay(250.milliseconds)
            }
            throw DeviceException("Appium did not start in a minute.")
        } catch (e: Throwable) { process.stop(); throw e }
    }

    private fun answers(url: String): Boolean = try {
        (URI(url).toURL().openConnection() as HttpURLConnection).run { connectTimeout = 500; readTimeout = 2000; responseCode == 200 }
    } catch (_: IOException) { false }

    private companion object { const val VERSION = "3" }
}
