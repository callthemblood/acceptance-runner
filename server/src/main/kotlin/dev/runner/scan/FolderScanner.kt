package dev.runner.scan

import dev.runner.config.FolderConfig
import dev.runner.config.FolderUse
import dev.runner.config.StartMode
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.relativeTo

enum class SuggestedUse { APP, TESTS, PAGES, PART, SKIP, ENVIRONMENT }

/** [reason] is a phrase without a full stop. [config] is null for folders that are not run on their own. */
data class FolderSuggestion(val path: String, val kind: String, val reason: String, val use: SuggestedUse, val config: FolderConfig?)

/** Suggests how to use the folders of a repository, going by well-known files. */
class FolderScanner {
    fun scan(root: Path, repo: String): List<FolderSuggestion> = Scan(root, repo, listFiles(root)).run()

    private fun listFiles(root: Path): List<String> {
        val files = if (root.resolve(".git").exists()) gitFiles(root) else walk(root)
        return files.filter { path -> path.split('/').none { it in SKIPPED } }
    }

    private fun gitFiles(root: Path): List<String> {
        val process = ProcessBuilder("git", "ls-files", "-z", "--cached", "--others", "--exclude-standard")
            .directory(root.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        val output = process.inputStream.use { it.readBytes().decodeToString() }
        check(process.waitFor() == 0) { "Git could not list the files of $root." }
        // A link is listed as a file, whatever it points to.
        return output.split('\u0000').filter { it.isNotEmpty() && !Files.isSymbolicLink(root.resolve(it)) }.distinct()
    }

    private fun walk(root: Path): List<String> = buildList {
        Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes) =
                if (dir != root && dir.name in SKIPPED) FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (attrs.isRegularFile) add(file.relativeTo(root).invariantSeparatorsPathString)
                return FileVisitResult.CONTINUE
            }
            override fun visitFileFailed(file: Path, exc: java.io.IOException) = FileVisitResult.CONTINUE
        })
    }

    private companion object { val SKIPPED = setOf("node_modules", ".git", ".gradle", ".dart_tool") }
}

private const val ROOT = "/"
private val COMPOSE = listOf("compose.yaml", "compose.yml", "docker-compose.yaml", "docker-compose.yml")
private val GRADLE = listOf("build.gradle.kts", "build.gradle")
private val GRADLE_SETTINGS = listOf("settings.gradle.kts", "settings.gradle")
private val SELENIUM = Regex("selenium", RegexOption.IGNORE_CASE)
/** Appium's client for Java and Kotlin. */
private val APPIUM = Regex("io\\.appium|java-client", RegexOption.IGNORE_CASE)
private val ANDROID = Regex("com\\.android\\.application|android\\.application")
private val LOCKS = mapOf("pnpm-lock.yaml" to "pnpm install --frozen-lockfile", "yarn.lock" to "yarn install --frozen-lockfile", "package-lock.json" to "npm ci")
private val PLAYWRIGHT = Regex("""playwright\.config\.(ts|js|mts|mjs|cts|cjs)""")

private class Scan(private val root: Path, private val repo: String, files: List<String>) {
    /** Folder to the names of the files directly in it. */
    private val names: Map<String, Set<String>> = files.groupBy({ parent(it) }, { it.substringAfterLast('/') }).mapValues { it.value.toSet() }
    /** Every folder, also those that hold only other folders. */
    private val folders: Set<String> = names.keys.flatMap { generateSequence(it) { p -> if (p == ROOT) null else parent(p) } }.toSet()

    fun run(): List<FolderSuggestion> {
        val flutter = folders.filter { has(it, "pubspec.yaml") && Regex("(?m)^\\s+flutter:").containsMatchIn(read(it, "pubspec.yaml")) }
        val parts = flutter.flatMap { app -> listOf("android", "ios").map { child(app, it) } }.filter { it in folders }
        val features = flutter.map { child(it, "lib/features") }.filter { f -> folders.count { it != ROOT && it != f && parent(it) == f } >= 3 }

        val found = folders.filter { f -> parts.none { isInside(f, it) } }.mapNotNull { suggest(it, it in flutter) } +
            parts.map { FolderSuggestion(it, "Flutter ${it.substringAfterLast('/')}", "Part of the Flutter application", SuggestedUse.PART, null) } +
            features.map { FolderSuggestion(it, "Features", "Each subfolder looks like a page", SuggestedUse.PAGES, null) }

        val webServer = found.filter { it.kind == "Playwright" }.firstNotNullOfOrNull { playwrightConfig(it.path).takeIf { text -> "webServer" in text } }?.substringAfter("webServer")?.take(600)
        return found
            .map { if (webServer != null && it.use == SuggestedUse.APP) it.copy(config = it.config?.copy(start = StartMode.BY_TESTS, build = it.config.build ?: prepare(it.path, webServer))) else it }
            .sortedWith(compareBy({ it.path != ROOT }, { it.path }))
    }

    private fun suggest(folder: String, flutter: Boolean): FolderSuggestion? {
        val gradle = GRADLE.firstOrNull { has(folder, it) }
        val compose = COMPOSE.firstOrNull { has(folder, it) }
        fun app(kind: String, file: String) = FolderSuggestion(
            folder, kind, listOfNotNull(file, compose).joinToString(" and ", prefix = "Has "), SuggestedUse.APP,
            FolderConfig(repo, folder, FolderUse.APP),
        )
        return when {
            names[folder].orEmpty().any(PLAYWRIGHT::matches) -> tests(folder, "Playwright", "Has a Playwright configuration", install(folder) + buildScript(folder)?.let { " && $it" }.orEmpty(), "npx playwright test", null)
            gradle != null && APPIUM.containsMatchIn(read(folder, gradle)) ->
                tests(folder, "Appium", "$gradle uses Appium", null, "${tool(folder, "gradlew", "./gradlew")} test --tests {filter}", "build/test-results/**/*.xml")
            has(folder, "pom.xml") && APPIUM.containsMatchIn(read(folder, "pom.xml")) ->
                tests(folder, "Appium", "pom.xml uses Appium", null, "${tool(folder, "mvnw", "mvn")} test -Dtest={filter}", "target/surefire-reports/*.xml")
            gradle != null && SELENIUM.containsMatchIn(read(folder, gradle)) ->
                tests(folder, "Selenium", "$gradle uses Selenium", null, "${tool(folder, "gradlew", "./gradlew")} test --tests {filter}", "build/test-results/**/*.xml")
            has(folder, "pom.xml") && SELENIUM.containsMatchIn(read(folder, "pom.xml")) ->
                tests(folder, "Selenium", "pom.xml uses Selenium", null, "${tool(folder, "mvnw", "mvn")} test -Dtest={filter}", "target/surefire-reports/*.xml")
            flutter -> app("Flutter", "pubspec.yaml with Flutter")
            has(folder, "angular.json") -> app("Angular", "angular.json")
            has(folder, "package.json") && Regex("\"react\"\\s*:").containsMatchIn(read(folder, "package.json")) -> app("React", "package.json with React")
            gradle != null && ANDROID.containsMatchIn(read(folder, gradle)) -> FolderSuggestion(folder, "Android", "Has $gradle of an Android application", SuggestedUse.APP,
                FolderConfig(repo, folder, FolderUse.APP, build = "${tool(folder, "gradlew", "./gradlew")} assembleDebug", start = StartMode.BY_TESTS))
            gradle != null && !isModule(folder, GRADLE_SETTINGS) && !(has(folder, "gradlew") && folders.any { it != folder && isInside(it, folder.takeIf { f -> f != ROOT } ?: "") && GRADLE.any { g -> has(it, g) && ANDROID.containsMatchIn(read(it, g)) } }) -> app("Gradle", gradle)
            has(folder, "pom.xml") && !isModule(folder, listOf("pom.xml")) -> app("Maven", "pom.xml")
            has(folder, "pyproject.toml") -> app("Python", "pyproject.toml")
            has(folder, "Dockerfile") -> app("Docker", "Dockerfile")
            compose != null -> FolderSuggestion(folder, "Docker Compose", "Has $compose", SuggestedUse.ENVIRONMENT, null)
            else -> null
        }
    }

    private fun tests(folder: String, kind: String, reason: String, install: String?, run: String, results: String?) = FolderSuggestion(
        folder, kind, reason, SuggestedUse.TESTS,
        FolderConfig(repo, folder, FolderUse.TESTS, framework = kind.lowercase(), install = install, run = run, results = results),
    )

    /** With the lock file of the folder or the nearest one above, as in a workspace. */
    private fun install(folder: String): String {
        val above = generateSequence(folder) { if (it == ROOT) null else parent(it) }.toList()
        val at = above.indexOfFirst { f -> LOCKS.keys.any { has(f, it) } }
        if (at < 0) return if (above.indexOfFirst { has(it, "package.json") }.let { it <= 0 }) "npm install" else "cd ${"../".repeat(above.indexOfFirst { has(it, "package.json") }).trimEnd('/')} && npm install"
        val command = LOCKS.entries.first { has(above[at], it.key) }.value
        return if (at == 0) command else "cd ${"../".repeat(at).trimEnd('/')} && $command"
    }

    /** A script beside the tests that builds the application they start. */
    private fun buildScript(folder: String): String? {
        val config = playwrightConfig(folder)
        if ("webServer" !in config || !has(folder, "package.json")) return null
        val name = Regex("\"((?:build[:-](?:app|web|site)|(?:app|web|site)[:-]build))\"\\s*:").find(read(folder, "package.json"))?.groupValues?.get(1) ?: return null
        // The configuration may already call it.
        return "npm run $name".takeIf { name !in config }
    }

    /** What an application needs before the tests can start it: its packages, and a build unless a development server is used. */
    private fun prepare(folder: String, webServer: String): String? {
        if (has(folder, "pubspec.yaml")) return "flutter build web".takeIf { "build/web" in webServer && names.keys.none { f -> names.getValue(f).any(PLAYWRIGHT::matches) && buildScript(f) != null } }
        if (!has(folder, "package.json")) return null
        val scripts = Regex(""""scripts"\s*:\s*\{([^}]*)}""").find(read(folder, "package.json"))?.groupValues?.get(1).orEmpty()
        val build = "\"build\"" in scripts && !Regex("\\bdev\\b|webpack serve|ng serve").containsMatchIn(webServer)
        val run = if (has(folder, "pnpm-lock.yaml")) "pnpm build" else if (has(folder, "yarn.lock")) "yarn build" else "npm run build"
        val install = install(folder)
        return if (!build) install else (if (install.startsWith("cd ")) "($install)" else install) + " && $run"
    }

    /** The build tool's wrapper, seen from [folder]: its own or the nearest one above. */
    private fun tool(folder: String, wrapper: String, otherwise: String): String {
        val steps = generateSequence(folder) { if (it == ROOT) null else parent(it) }.indexOfFirst { has(it, wrapper) }
        return when (steps) { -1 -> otherwise; 0 -> "./$wrapper"; else -> "../".repeat(steps) + wrapper }
    }

    /** True for a module of a bigger build, which is set up as one folder. */
    private fun isModule(folder: String, markers: List<String>) =
        generateSequence(folder) { if (it == ROOT) null else parent(it) }.drop(1).any { above -> markers.any { has(above, it) } }

    private fun playwrightConfig(folder: String) = read(folder, names.getValue(folder).first(PLAYWRIGHT::matches))
    private fun has(folder: String, file: String) = file in names[folder].orEmpty()
    private fun read(folder: String, file: String): String =
        root.resolve(child(folder, file)).takeIf { it.isRegularFile() && it.fileSize() < 1_000_000 }?.readText().orEmpty()
}

private fun parent(path: String) = path.substringBeforeLast('/', ROOT)
private fun child(folder: String, name: String) = if (folder == ROOT) name else "$folder/$name"
private fun isInside(path: String, folder: String) = path == folder || path.startsWith("$folder/")
