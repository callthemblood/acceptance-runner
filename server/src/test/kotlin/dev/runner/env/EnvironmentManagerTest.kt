package dev.runner.env

import com.sun.net.httpserver.HttpServer
import dev.runner.config.EnvironmentConfig
import dev.runner.process.ProcessRunner
import dev.runner.process.SecretMask
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.exists
import kotlin.io.path.readLines
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@Timeout(60)
class EnvironmentManagerTest {
    @TempDir lateinit var dir: Path
    private val lines = CopyOnWriteArrayList<String>()
    private val servers = mutableListOf<HttpServer>()
    private val manager = EnvironmentManager(ProcessRunner(), HttpProbe())

    @AfterTest fun close() = servers.forEach { it.stop(0) }

    private fun server(status: () -> Int): String {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { it.sendResponseHeaders(status(), -1); it.close() }
        server.start(); servers += server
        return "http://127.0.0.1:${server.address.port}/health"
    }
    private fun freeUrl() = "http://127.0.0.1:${ServerSocket(0).use { it.localPort }}/"

    private suspend fun start(env: EnvironmentConfig, variables: Map<String, String> = emptyMap()) =
        manager.start(ComposeProject(42, dir.resolve("tools"), ProcessRunner()), env, dir, variables, SecretMask(emptyList())) { lines += it }
    private fun failureOf(env: EnvironmentConfig, variables: Map<String, String> = emptyMap()) =
        runBlocking { assertFailsWith<EnvironmentException> { start(env, variables) }.message!! }
    private fun variablesIn(file: String) = dir.resolve(file).readLines().associate { it.substringBefore('=') to it.substringAfter('=') }

    @Test fun `start and stop get the variables`() = runBlocking {
        start(EnvironmentConfig(start = "env > started", stop = "env > stopped"), mapOf("TOKEN" to "x")).stop()
        assertEquals("x", variablesIn("started")["TOKEN"])
        assertEquals("x", variablesIn("stopped")["TOKEN"])
    }

    @Test fun `address already in use stops the run`() {
        val url = server { 500 }
        assertEquals("Something already answers at $url. Stop it and run again.", failureOf(EnvironmentConfig(start = "touch started", stop = "touch stopped", ready = url)))
        assertFalse(dir.resolve("started").exists())
        assertFalse(dir.resolve("stopped").exists())
    }

    @Test fun `waits until the address answers with success`() = runBlocking {
        val url = freeUrl()
        val job = launch(Dispatchers.IO) {
            while (!dir.resolve("started").exists()) delay(20)
            var calls = 0
            val server = HttpServer.create(InetSocketAddress("127.0.0.1", java.net.URI(url).port), 0)
            server.createContext("/") { dir.resolve("calls").writeText("${++calls}"); it.sendResponseHeaders(if (calls < 3) 503 else 204, -1); it.close() }
            server.start(); servers += server
        }
        start(EnvironmentConfig(start = "touch started", ready = url))
        assertEquals("3", dir.resolve("calls").readText())
        job.join()
    }

    @Test fun `too slow is an error, and the environment is stopped`() {
        val message = failureOf(EnvironmentConfig(start = "echo starting", stop = "touch stopped", ready = freeUrl(), timeout = 1.seconds))
        assertEquals("The application did not respond within 1s.", message)
        assertTrue(dir.resolve("stopped").exists())
        assertContains(lines, "starting")
    }

    @Test fun `a failed start is an error, and the environment is stopped`() {
        assertEquals("The start command ended with code 7.", failureOf(EnvironmentConfig(start = "exit 7", stop = "touch stopped", ready = freeUrl())))
        assertTrue(dir.resolve("stopped").exists())
    }

    @Test fun `a start command may keep running and is ended on stop`() = runBlocking {
        val url = freeUrl(); val port = java.net.URI(url).port
        val started = start(EnvironmentConfig(start = "exec python3 -m http.server $port --bind 127.0.0.1", ready = url))
        assertEquals(200, HttpProbe().status(url))
        started.stop()
        assertEquals(null, HttpProbe().status(url))
    }

    @Test fun `cancelling during start stops the environment`() = runBlocking {
        val job = launch(Dispatchers.IO) { start(EnvironmentConfig(start = "touch started; sleep 60", stop = "touch stopped")) }
        while (!dir.resolve("started").exists()) delay(20)
        job.cancelAndJoin()
        assertTrue(dir.resolve("stopped").exists())
    }

    @Test fun `an address without a start command starts nothing`() = runBlocking {
        start(EnvironmentConfig(url = "https://staging.example.com", stop = "touch stopped")).stop()
        assertFalse(dir.resolve("stopped").exists())
    }

}
