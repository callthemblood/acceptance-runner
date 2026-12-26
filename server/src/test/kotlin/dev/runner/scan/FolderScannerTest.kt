package dev.runner.scan

import dev.runner.config.FolderUse
import dev.runner.config.StartMode
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createParentDirectories
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FolderScannerTest {
    @TempDir lateinit var root: Path

    private fun file(path: String, text: String = "") = root.resolve(path).createParentDirectories().writeText(text)
    private fun scan() = FolderScanner().scan(root, "demo")
    private fun List<FolderSuggestion>.at(path: String) = single { it.path == path }

    private fun flutter() {
        file("pubspec.yaml", "name: demo\ndependencies:\n  flutter:\n    sdk: flutter\n")
        file("android/build.gradle.kts")
        file("android/app/build.gradle.kts")
        file("ios/Runner.xcodeproj/project.pbxproj")
        file("test/acceptance/playwright.config.ts", "export default {}")
        file("test/acceptance/package-lock.json")
    }

    @Test fun `flutter application with its tests inside`() {
        flutter()
        val found = scan()
        assertEquals(listOf("/", "android", "ios", "test/acceptance"), found.map { it.path })
        assertEquals(SuggestedUse.APP to "Flutter", found.at("/").let { it.use to it.kind })
        assertEquals(FolderUse.APP, found.at("/").config!!.use)
        assertEquals("demo", found.at("/").config!!.repo)
        assertEquals(listOf(SuggestedUse.PART, SuggestedUse.PART), listOf("android", "ios").map { found.at(it).use })
        val tests = found.at("test/acceptance")
        assertEquals(SuggestedUse.TESTS to "Playwright", tests.use to tests.kind)
        assertEquals("playwright", tests.config!!.framework)
        assertEquals("npm ci", tests.config.install)
        assertEquals("npx playwright test", tests.config.run)
        assertEquals(StartMode.ENVIRONMENT, found.at("/").config!!.start)
    }

    @Test fun `tests that start a web server start the application`() {
        flutter()
        file("test/acceptance/playwright.config.ts", "export default { webServer: { command: 'serve' } }")
        assertEquals(StartMode.BY_TESTS, scan().at("/").config!!.start)
    }

    @Test fun `a workspace is installed where its lock file is, and an application is built for its web server`() {
        file("pnpm-lock.yaml"); file("package.json", "{}")
        file("apps/e2e/package.json", "{}"); file("apps/e2e/playwright.config.ts", "export default { webServer: { command: 'pnpm preview' } }")
        file("apps/web/package.json", "{ \"scripts\": { \"build\": \"vite build\", \"preview\": \"vite preview\" }, \"dependencies\": { \"react\": \"19\" } }")
        assertEquals("cd ../.. && pnpm install --frozen-lockfile", scan().at("apps/e2e").config!!.install)
        assertEquals("(cd ../.. && pnpm install --frozen-lockfile) && npm run build", scan().at("apps/web").config!!.build)
        file("apps/e2e/playwright.config.ts", "export default { webServer: { command: 'pnpm dev' } }")
        assertEquals("cd ../.. && pnpm install --frozen-lockfile", scan().at("apps/web").config!!.build)
    }

    @Test fun `gradle with selenium is tests`() {
        file("build.gradle.kts", "dependencies { testImplementation(\"org.seleniumhq.selenium:selenium-java:4.0.0\") }")
        val config = scan().single().also { assertEquals(SuggestedUse.TESTS to "Selenium", it.use to it.kind) }.config!!
        assertEquals("selenium", config.framework)
        assertEquals("./gradlew test --tests {filter}", config.run)
        assertEquals("build/test-results/**/*.xml", config.results)
    }

    @Test fun `gradle tests in a module use the wrapper of the build above`() {
        file("gradlew"); file("settings.gradle.kts"); file("build.gradle.kts")
        file("app/build.gradle.kts")
        file("tests/e2e/build.gradle.kts", "libs.selenium.java")
        val found = scan()
        assertEquals("../../gradlew test --tests {filter}", found.at("tests/e2e").config!!.run)
        assertEquals(listOf("/", "tests/e2e"), found.map { it.path })
    }

    @Test fun `maven with selenium is tests`() {
        file("pom.xml", "<artifactId>selenium-java</artifactId>")
        val config = scan().single().config!!
        assertEquals("mvn test -Dtest={filter}", config.run)
        assertEquals("target/surefire-reports/*.xml", config.results)
    }

    @Test fun `gradle without selenium is an application`() {
        file("build.gradle.kts", "plugins { application }")
        assertEquals(SuggestedUse.APP to "Gradle", scan().single().let { it.use to it.kind })
    }

    @Test fun `angular and react`() {
        file("admin/angular.json", "{}"); file("admin/package.json", "{}"); file("admin/Dockerfile")
        file("shop/package.json", """{ "dependencies": { "react": "^19" } }""")
        file("tools/package.json", "{}")
        assertEquals(listOf("admin" to "Angular", "shop" to "React"), scan().map { it.path to it.kind })
    }

    @Test fun `folder with several features is a list of pages`() {
        flutter()
        listOf("home", "goals", "settings").forEach { file("lib/features/$it/page.dart") }
        assertEquals(SuggestedUse.PAGES, scan().at("lib/features").use)
        assertNull(scan().at("lib/features").config)
    }

    @Test fun `two features are not a list of pages`() {
        flutter()
        listOf("home", "goals").forEach { file("lib/features/$it/page.dart") }
        assertEquals(emptyList(), scan().filter { it.use == SuggestedUse.PAGES })
    }

    @Test fun `compose file is an environment`() {
        file("deploy/docker-compose.yml"); file("api/pyproject.toml"); file("api/compose.yaml")
        val found = scan()
        assertEquals(SuggestedUse.ENVIRONMENT, found.at("deploy").use)
        assertEquals(SuggestedUse.APP, found.at("api").use)
        assertContains(found.at("api").reason, "compose.yaml")
    }

    @Test fun `dependencies and ignored folders are skipped`() {
        file("node_modules/x/playwright.config.ts"); file(".gitignore", "out/\n"); file("out/angular.json")
        ProcessBuilder("git", "init", "-q", ".").directory(root.toFile()).start().waitFor()
        assertEquals(emptyList(), scan())
    }

    @Test fun `links are not followed`() {
        file("web/angular.json")
        Files.createSymbolicLink(root.resolve("web/up"), root)
        root.resolve("empty").createDirectories()
        assertEquals(listOf("web"), scan().map { it.path })
    }

    @Test fun `a script that builds the application is part of the installation`() {
        flutter()
        file("test/acceptance/package.json", """{ "scripts": { "build:app": "cd ../.. && flutter build web", "test": "playwright test" } }"""); file("test/acceptance/package-lock.json")
        file("test/acceptance/playwright.config.ts", "export default { webServer: { command: 'npx http-server ../../build/web' } }")
        assertEquals("npm ci && npm run build:app", scan().at("test/acceptance").config!!.install)
        assertNull(scan().at("/").config!!.build)
        file("test/acceptance/package.json", "{}")
        assertEquals("npm ci" to "flutter build web", scan().let { it.at("test/acceptance").config!!.install!! to it.at("/").config!!.build!! })
    }
}
