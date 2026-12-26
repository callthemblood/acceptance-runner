package dev.runner.mobile

import dev.runner.process.ProcessRunner
import dev.runner.process.SecretMask
import dev.runner.process.awaitOrStop
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.exists
import kotlin.io.path.isExecutable
import kotlin.io.path.isRegularFile
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

data class Answer(val code: Int, val lines: List<String>) { val ok get() = code == 0; val text get() = lines.joinToString("\n") }

/** Programs of this computer. Android Studio and Xcode install theirs without adding them to the PATH, so Runner looks in the usual places too. */
open class Tools(private val processes: ProcessRunner, val computer: Map<String, String> = System.getenv(), private val user: Path = Path.of(System.getProperty("user.home"))) {
    /** The Android SDK, where `adb` and the emulator are. */
    val androidHome: Path? by lazy {
        (listOfNotNull(computer["ANDROID_HOME"], computer["ANDROID_SDK_ROOT"]).map(Path::of) + listOf(user.resolve("Library/Android/sdk"), user.resolve("Android/Sdk"))).firstOrNull { it.resolve("platform-tools").exists() }
    }

    fun find(program: String): Path? {
        val sdk = androidHome?.let { listOf(it.resolve("platform-tools/$program"), it.resolve("emulator/$program")) }.orEmpty()
        return (computer["PATH"].orEmpty().split(':').filter { it.startsWith("/") }.map { Path.of(it).resolve(program) } + sdk).firstOrNull { it.isRegularFile() && it.isExecutable() }
    }

    /** Runs a short command. Null when the program is missing or gives no answer in time. */
    open suspend fun ask(program: String, vararg args: String, limit: Duration = 15.seconds, dir: Path = user): Answer? {
        val path = if (program.startsWith("/")) program else find(program)?.toString() ?: return null
        val lines = CopyOnWriteArrayList<String>()
        return try {
            val process = processes.start(listOf(path) + args, dir, variables(), SecretMask(emptyList())) { lines += it }
            withTimeoutOrNull(limit) { process.awaitOrStop() }?.let { Answer(it, lines.toList()) }
        } catch (_: IOException) { null }
    }

    fun start(program: Path, args: List<String>, onLine: (String) -> Unit = {}) = processes.start(listOf(program.toString()) + args, user, variables(), SecretMask(emptyList()), onLine)

    /** What Appium and the tests need to find the same tools. */
    fun variables(): Map<String, String> = androidHome?.let { sdk ->
        mapOf("ANDROID_HOME" to sdk.toString(), "ANDROID_SDK_ROOT" to sdk.toString(), "PATH" to "${computer["PATH"].orEmpty()}:$sdk/platform-tools:$sdk/emulator")
    }.orEmpty()
}
