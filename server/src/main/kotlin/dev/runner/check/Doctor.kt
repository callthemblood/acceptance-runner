package dev.runner.check

import dev.runner.config.FolderConfig
import dev.runner.config.FolderUse
import dev.runner.config.ProjectConfig
import dev.runner.git.GitClient
import dev.runner.git.GitException
import dev.runner.mobile.Appium
import dev.runner.mobile.Devices
import dev.runner.mobile.Tools
import dev.runner.run.EnvFile
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.Serializable
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.time.Duration.Companion.seconds

/** `FAIL`: a run cannot work. `WARN`: it can, but something will be missing. */
enum class CheckStatus { OK, WARN, FAIL }
/** [fix]: what to do, for everything that is not OK. [action]: something Runner can do itself, such as `install-appium`. */
@Serializable data class Check(val group: String, val name: String, val status: CheckStatus, val text: String, val fix: String? = null, val action: String? = null)

/** Looks whether a project can run on this computer, without running any of its commands. */
class Doctor(private val git: GitClient, private val tools: Tools, private val devices: Devices, private val appium: Appium) {
    suspend fun check(config: ProjectConfig, configDir: Path): List<Check> = coroutineScope {
        val tests = config.folders.filter { it.value.use == FolderUse.TESTS }
        if (tests.isEmpty()) return@coroutineScope listOf(Check(PROJECT, "Tests", CheckStatus.FAIL, "No folder is used as tests.", "Set up a folder with tests in Configuration."))
        val started = config.environments.values.flatMap { it.services.values + it }
        val commands = config.folders.values.flatMap { listOfNotNull(it.install, it.build, it.before, it.run, it.after) } + started.flatMap { listOfNotNull(it.start, it.stop) }
        val jobs = listOf(
            async { config.repos.map { (name, repo) -> async { repository(config, name, repo.url, repo.branch) } }.awaitAll().flatten() },
            async { programs(commands) },
            async { tests.flatMap { (key, folder) -> settings(key, folder, configDir) } + started.flatMap { env -> file(env.envFile, configDir) } },
            async { config.environments.flatMap { (name, env) -> env.services.flatMap { (service, s) -> environment("$name, $service", s.ready, null) } + environment(name, env.ready.takeIf { env.start != null }.orEmpty(), env.url) } },
            async { tests.values.map { it.framework }.distinct().flatMap { browsers(it) } },
            async { if (tests.values.any { it.framework == "appium" }) mobile(ownServer(tests.values, configDir)) else emptyList() },
        )
        jobs.awaitAll().flatten().distinct().sortedBy { GROUPS.indexOf(it.group) }
    }

    private suspend fun repository(config: ProjectConfig, name: String, url: String, branch: String): List<Check> {
        val sha = try {
            git.fetch(url); git.resolve(url, branch)
        } catch (e: GitException) {
            val fix = if ("Branch" in e.message.orEmpty()) "Correct the default branch in Configuration." else "Try \"git ls-remote $url\" in the terminal. It must work without a question."
            return listOf(Check(PROJECT, "Repository $name", CheckStatus.FAIL, e.message.orEmpty(), fix))
        }
        val folders = config.folders.filter { it.value.repo == name }
        val files = git.files(url, sha)
        return listOf(Check(PROJECT, "Repository $name", CheckStatus.OK, "Can be read. $branch is at ${sha.take(7)}.")) + folders.flatMap { (key, folder) ->
            val path = folder.path.trim('/').let { if (it.isEmpty()) "" else "$it/" }
            val inside = files.filter { it.startsWith(path) }.map { it.removePrefix(path) }
            if (inside.isEmpty()) listOf(Check(PROJECT, "Folder $key", CheckStatus.FAIL, "${folder.path} does not exist on $branch.", "Correct the path in Configuration."))
            else listOf(Check(PROJECT, "Folder $key", CheckStatus.OK, "${inside.size} files on $branch.")) + if (folder.use == FolderUse.TESTS) advice(key, folder, inside, config, url, sha, path) else emptyList()
        }
    }

    private suspend fun advice(key: String, folder: FolderConfig, files: List<String>, config: ProjectConfig, url: String, sha: String, path: String): List<Check> = buildList {
        if (folder.install?.trim()?.startsWith("npm ci") == true && "package-lock.json" !in files) add(Check(PROJECT, "Install command of $key", CheckStatus.FAIL, "npm ci needs a package-lock.json in ${folder.path}, and there is none.", "Use npm install, or the command of your package manager in the folder with the lock file."))
        val deployed = config.environments.filterValues { it.start == null && it.url != null }.keys
        if (deployed.isNotEmpty() && !git.holds(url, sha, "RUNNER_URL", folder.path)) add(Check(PROJECT, "Address for the tests", CheckStatus.WARN, "The tests of $key never read RUNNER_URL, so they may test another address than ${deployed.joinToString()}.",
            if (folder.framework == "playwright") "In playwright.config: baseURL: process.env.RUNNER_URL ?? 'http://localhost:3000'" else "Where the tests open the application: System.getenv(\"RUNNER_URL\")"))
        if (folder.framework == "playwright") {
            if (!folder.traceAlways) add(Check(REPORTS, "Page loads and requests", CheckStatus.WARN, "$key records them only for failed tests.", "Set Traces to \"For every test\" for this folder, if runs may take a little longer."))
            val settings = files.firstOrNull { Regex("""playwright\.config\.[cm]?[jt]s""").matches(it) }?.let { git.text(url, sha, path + it) }
            if (settings != null && "webServer" in settings && !Regex("reuseExistingServer:\\s*!\\s*process\\.env\\.CI|reuseExistingServer:\\s*false").containsMatchIn(settings) && "reuseExistingServer" in settings) {
                add(Check(REPORTS, "The tested application", CheckStatus.WARN, "The tests may use an application that is already open on this computer.", "Set reuseExistingServer to !process.env.CI. Runner sets CI."))
            }
        } else {
            if (folder.results == null && !Regex("gradle|mvn").containsMatchIn(folder.run.orEmpty())) add(Check(PROJECT, "Result files of $key", CheckStatus.WARN, "Runner looks for them in build/test-results.", "If the command puts its JUnit XML files somewhere else, set \"Result files\" for this folder."))
            if ("{filter}" !in folder.run.orEmpty()) add(Check(REPORTS, "Repeating single tests", CheckStatus.WARN, "The test command of $key has no {filter}.", "For Gradle: ./gradlew test --tests {filter}. For Maven: mvn test -Dtest={filter}."))
            if (files.none { it.endsWith("RunnerEvidence.kt") || it.endsWith("RunnerEvidence.java") }) add(Check(REPORTS, "Steps, page loads and requests", CheckStatus.WARN, "The tests of $key do not record them.", "Copy RunnerEvidence.kt from the examples into the tests. The Guide shows how."))
            if (folder.artifacts == null) add(Check(REPORTS, "Screenshots", CheckStatus.WARN, "$key does not say where its screenshots are.", "Set \"Screenshots and traces\" for this folder, for example build/screenshots."))
        }
    }

    private suspend fun programs(commands: List<String>): List<Check> = coroutineScope {
        // What stands in quotes is no command.
        val words = commands.map { it.replace(Regex(""""[^"]*"|'[^']*'"""), "_") }.flatMap { it.split(Regex("""&&|\|\||[;|]""")) }
            .mapNotNull { part -> part.trim().trimStart('(').trim().split(Regex("\\s+")).dropWhile { it in KEYWORDS || "=" in it }.firstOrNull() }.filter { it.isNotEmpty() }.toSet()
        val needed = linkedSetOf<String>()
        for (word in words) when {
            word in setOf("npm", "npx", "node") -> needed += listOf("node", "npm")
            word.endsWith("gradlew") || word.endsWith("mvnw") || word == "gradle" || word == "mvn" -> { needed += "java"; if ('/' !in word) needed += word }
            word == "docker" -> needed += "docker"
            Regex("""[a-z][\w.-]*""").matches(word) && word !in SHELL -> needed += word
        }
        needed.map { async { program(it) } }.awaitAll()
    }

    private suspend fun program(name: String): Check {
        // Of a program Runner does not know it cannot be sure: the command may bring it along.
        fun missing() = Check(COMPUTER, name, if (name in INSTALL) CheckStatus.FAIL else CheckStatus.WARN, "$name was not found.", INSTALL[name] ?: "Install it, or correct the command in Configuration, unless the command itself provides it.")
        if (tools.find(name) == null) return missing()
        return when (name) {
            "docker" -> if (tools.ask("docker", "info", "--format", "{{.ServerVersion}}", limit = 20.seconds)?.ok == true) Check(COMPUTER, name, CheckStatus.OK, "Docker is running.")
                else Check(COMPUTER, name, CheckStatus.FAIL, "Docker is installed, but it is not running.", "Open Docker Desktop and wait until it has started.")
            // macOS has a program "java" that only says there is no Java.
            "java" -> tools.ask("java", "-version")?.takeIf { it.ok }?.let { Check(COMPUTER, name, CheckStatus.OK, it.lines.first { line -> !line.startsWith("Picked up") }) } ?: missing()
            "node", "npm", "pnpm", "yarn", "mvn", "gradle", "python3" -> Check(COMPUTER, name, CheckStatus.OK, tools.ask(name, "--version")?.lines?.firstOrNull { it.any(Char::isDigit) } ?: "Found.")
            else -> Check(COMPUTER, name, CheckStatus.OK, "Found.")
        }
    }

    private fun settings(key: String, folder: FolderConfig, dir: Path): List<Check> {
        val found = file(folder.envFile, dir)
        if (found.any { it.status == CheckStatus.FAIL }) return found
        val values = folder.envFile?.let { path(it, dir) }?.let { EnvFile.parse(it.readText()) }.orEmpty()
        return found + folder.secrets.filter { (values[it] ?: tools.computer[it]).isNullOrEmpty() }.map {
            Check(PROJECT, "Secret $it", CheckStatus.FAIL, "It has no value.", "Add $it to the env_file of $key, or set it where you start Runner.")
        }
    }
    private fun file(name: String?, dir: Path): List<Check> = if (name == null) emptyList() else path(name, dir).let {
        listOf(if (it.isRegularFile()) Check(PROJECT, "Settings file", CheckStatus.OK, "$it was found.") else Check(PROJECT, "Settings file", CheckStatus.FAIL, "$it was not found.", "Create the file, or correct env_file."))
    }
    private fun path(name: String, dir: Path): Path = if (name.startsWith("~/")) Path.of(System.getProperty("user.home"), name.drop(2)) else dir.resolve(name).normalize()

    private fun environment(name: String, ready: List<String>, url: String?): List<Check> = ready.map {
            if (answers(it)) Check(PROJECT, "Environment $name", CheckStatus.WARN, "Something already answers at $it.", "Stop it before a run. Runner starts the application itself.")
            else Check(PROJECT, "Environment $name", CheckStatus.OK, "$it is free.")
        } + listOfNotNull(url?.takeIf { ready.isEmpty() }?.let {
            if (answers(it)) Check(PROJECT, "Environment $name", CheckStatus.OK, "$it can be reached.") else Check(PROJECT, "Environment $name", CheckStatus.WARN, "$it cannot be reached now.", "Check the address and the VPN.")
        })
    private fun answers(address: String): Boolean = try {
        val uri = URI(address); val port = if (uri.port > 0) uri.port else if (uri.scheme == "https") 443 else 80
        Socket().use { it.connect(InetSocketAddress(uri.host, port), 3000) }; true
    } catch (_: IOException) { false }

    private fun browsers(framework: String?): List<Check> = when (framework) {
        "selenium" -> listOf(if (CHROME.any { Path.of(it).exists() } || listOf("google-chrome", "chromium", "chrome").any { tools.find(it) != null }) Check(COMPUTER, "Chrome", CheckStatus.OK, "Found.")
            else Check(COMPUTER, "Chrome", CheckStatus.WARN, "Google Chrome was not found.", "Install the browser your tests use."))
        "playwright" -> {
            val user = Path.of(System.getProperty("user.home"))
            val caches = listOfNotNull(tools.computer["PLAYWRIGHT_BROWSERS_PATH"]?.let(Path::of), user.resolve("Library/Caches/ms-playwright"), user.resolve(".cache/ms-playwright"))
            val found = caches.filter { it.isDirectory() }.flatMap { it.listDirectoryEntries() }.map { it.fileName.toString().substringBefore('-').substringBefore('_') }.filter { it in setOf("chromium", "firefox", "webkit") }.toSortedSet()
            listOf(if (found.isNotEmpty()) Check(COMPUTER, "Playwright browsers", CheckStatus.OK, "Installed: ${found.joinToString()}.")
                else Check(COMPUTER, "Playwright browsers", CheckStatus.WARN, "None is installed.", "Set the install command to \"npm ci && npx playwright install\"."))
        }
        else -> emptyList()
    }

    /** `APPIUM_URL` in an env_file: the person runs Appium themselves. */
    private fun ownServer(tests: Collection<FolderConfig>, dir: Path): String? = tests.filter { it.framework == "appium" }.firstNotNullOfOrNull { folder ->
        folder.env["APPIUM_URL"] ?: folder.envFile?.let { path(it, dir) }?.takeIf { it.isRegularFile() }?.let { EnvFile.parse(it.readText())["APPIUM_URL"] }
    }

    private suspend fun mobile(own: String?): List<Check> = coroutineScope {
        val server = async {
            if (own != null) return@async listOf(if (answers(own)) Check(MOBILE, "Appium", CheckStatus.OK, "Your server answers at $own.") else Check(MOBILE, "Appium", CheckStatus.FAIL, "Nothing answers at $own.", "Start your Appium server, or remove APPIUM_URL from the env_file."))
            val version = appium.version() ?: return@async listOf(Check(MOBILE, "Appium", CheckStatus.FAIL, "Appium was not found.", "Runner can install it into its own folder.", "install-appium"))
            val drivers = appium.drivers()
            val missing = listOfNotNull("uiautomator2".takeIf { tools.androidHome != null }, "xcuitest".takeIf { tools.find("xcrun") != null }) - drivers
            listOf(Check(MOBILE, "Appium", CheckStatus.OK, "Version $version."),
                if (missing.isEmpty() && drivers.isNotEmpty()) Check(MOBILE, "Appium drivers", CheckStatus.OK, drivers.sorted().joinToString())
                else Check(MOBILE, "Appium drivers", if (drivers.isEmpty()) CheckStatus.FAIL else CheckStatus.WARN, "Not installed: ${missing.ifEmpty { listOf("uiautomator2") }.joinToString()}.", "Runner can install them.", "install-appium"))
        }
        val phones = async {
            val all = devices.list(); val ready = all.filter { it.ready }
            listOf(when {
                ready.isNotEmpty() -> Check(MOBILE, "Devices", CheckStatus.OK, "Ready: ${ready.joinToString { it.name }}.")
                all.any { it.kind != "phone" } -> Check(MOBILE, "Devices", CheckStatus.OK, "None is running. Runner starts the one you choose, out of ${all.size}.")
                else -> Check(MOBILE, "Devices", CheckStatus.FAIL, "No phone, emulator or simulator was found.", "Connect a phone with USB debugging, or make a virtual device in Android Studio or Xcode.")
            }) + all.filter { it.kind == "phone" && it.note != null }.map { Check(MOBILE, it.name, CheckStatus.WARN, "The phone is not ready.", it.note) }
        }
        val sdk = if (tools.androidHome != null) Check(MOBILE, "Android SDK", CheckStatus.OK, "${tools.androidHome}") else Check(MOBILE, "Android SDK", CheckStatus.WARN, "It was not found.", "Install Android Studio, or set ANDROID_HOME. For iOS only it is not needed.")
        server.await() + sdk + phones.await()
    }

    private companion object {
        const val PROJECT = "Project"; const val COMPUTER = "This computer"; const val MOBILE = "Mobile"; const val REPORTS = "Better reports"
        val GROUPS = listOf(PROJECT, COMPUTER, MOBILE, REPORTS)
        val KEYWORDS = setOf("if", "then", "else", "elif", "fi", "do", "done", "while", "for", "!", "{", "}", "(", "time")
        val SHELL = setOf("[", "[[", "_", ":", "cd", "export", "echo", "true", "sh", "bash", "zsh", "sleep", "cp", "mv", "rm", "mkdir", "touch", "test", "source", "exit", "set", "exec", "env", "curl")
        val CHROME = listOf("/Applications/Google Chrome.app", "/opt/google/chrome/chrome")
        val INSTALL = mapOf(
            "node" to "Install Node.js 22 or newer from nodejs.org.", "npm" to "It comes with Node.js.", "gradle" to "Install Gradle, or use the wrapper ./gradlew.", "java" to "Install a JDK, for example Temurin 21 from adoptium.net.",
            "docker" to "Install Docker Desktop.", "mvn" to "Install Maven, or use the wrapper ./mvnw.", "pnpm" to "Run \"corepack enable\" once.", "yarn" to "Run \"corepack enable\" once.",
        )
    }
}
