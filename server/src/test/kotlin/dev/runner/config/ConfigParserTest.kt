package dev.runner.config

import java.time.DayOfWeek
import java.time.LocalTime
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.time.Duration.Companion.minutes

class ConfigParserTest {
    private fun parse(text: String) = ConfigParser.parse(text)
    private fun ok(text: String) = assertIs<ParseResult.Ok>(parse(text), "${parse(text)}").config
    private fun invalid(text: String) = assertIs<ParseResult.Invalid>(parse(text)).errors

    private fun yaml(url: String = "git@example.com:demo/e2e.git", folderRepo: String = "e2e", path: String = "/", run: String? = "npm test") = """
        project: Demo
        repos:
          e2e: { url: "$url", branch: main }
        folders:
          e2e:
            repo: $folderRepo
            path: $path
            use: tests
            framework: playwright
            ${if (run == null) "" else "run: $run"}
    """.trimIndent()

    private val specExample = """
        project: Demo CRM
        repos:
          crm-api: { url: git@github.com:demo/crm-api.git, branch: develop }
          crm-web: { url: git@github.com:demo/crm-web.git, branch: develop }
          crm-e2e: { url: git@bitbucket.org:demo/crm-e2e.git, branch: develop }
        folders:
          api: { repo: crm-api, path: /, use: app }
          web: { repo: crm-web, path: /, use: app, pages: angular-routes }
          e2e:
            repo: crm-e2e
            path: /
            use: tests
            framework: selenium
            run: ./gradlew test --tests {filter}
            results: build/test-results/**/*.xml
            page_objects: src/main/kotlin/pages
        environments:
          local:
            folder: api
            start: docker compose up -d --build
            stop: docker compose down -v
            ready: http://localhost:8080/health
            timeout: 5m
          staging:
            url: https://staging.example.com
            confirm: true
        known_failures:
          - { test: CartTest.adds, cause: "Timeout" }
        release:
          steps:
            - { name: Copy branches, type: copy, repos: app, target: "qa/release-{date}" }
    """.trimIndent()

    @Test fun `reads a project with several repositories`() {
        val config = ok(specExample)
        assertEquals("Demo CRM", config.project)
        assertEquals(RepoConfig("git@bitbucket.org:demo/crm-e2e.git", "develop"), config.repos["crm-e2e"])
        assertEquals("angular-routes", config.folders.getValue("web").pages)
        val e2e = config.folders.getValue("e2e")
        assertEquals(FolderUse.TESTS, e2e.use)
        assertEquals("src/main/kotlin/pages", e2e.pageObjects)
        val local = config.environments.getValue("local")
        assertEquals(5.minutes, local.timeout)
        assertEquals("api", local.folder)
        assertEquals(true, config.environments.getValue("staging").confirm)
        assertEquals(listOf(KnownFailure("CartTest.adds", "Timeout")), config.knownFailures)
    }

    @Test fun `reads a project with folders in one repository`() {
        val config = ok(
            """
            project: Demo tracker
            repos:
              tracker: { url: git@github.com:demo/tracker.git, branch: dev }
            folders:
              app:
                repo: tracker
                path: /
                use: app
                build: flutter build web --no-web-resources-cdn
                start: by-tests
                pages: lib/features/*
              acceptance:
                repo: tracker
                path: test/acceptance
                use: tests
                framework: playwright
                install: npm ci
                run: npx playwright test
                page_objects: pages
                env_file: ~/tracker.env
                secrets: [API_TOKEN]
            """.trimIndent(),
        )
        assertEquals(StartMode.BY_TESTS, config.folders.getValue("app").start)
        val tests = config.folders.getValue("acceptance")
        assertEquals("test/acceptance", tests.path)
        assertEquals("~/tracker.env", tests.envFile)
        assertEquals(listOf("API_TOKEN"), tests.secrets)
        assertEquals(StartMode.ENVIRONMENT, tests.start)
    }

    @Test fun `a new empty project is fine`() {
        assertEquals(ProjectConfig("New", emptyMap(), emptyMap()), ok("project: New\nrepos: {}\nfolders: {}\n"))
        assertEquals("New", ok("project: New\nrepos:\nfolders:\n").project)
    }

    @Test fun `unknown repo names the folder and line`() =
        assertEquals(ConfigError(6, "folders.e2e.repo", "Repository \"missing\" is not defined in repos."), invalid(yaml(folderRepo = "missing")).single())

    @Test fun `path cannot leave the repository`() =
        assertEquals("Path must stay inside the repository.", invalid(yaml(path = "../other")).single().message)

    @Test fun `url cannot start with a dash`() =
        assertEquals("Repository address is not valid.", invalid(yaml(url = "--upload-pack=x")).single().message)

    @Test fun `tests folder needs a run command`() = assertEquals("folders.e2e.run", invalid(yaml(run = null)).single().field)

    @Test fun `release section is accepted`() { ok(specExample) }

    @Test fun `unknown field is an error with its line`() =
        assertEquals(ConfigError(11, "folders.e2e.runn", "Unknown field \"runn\"."), invalid(yaml() + "\n    runn: x").single())

    @Test fun `text that is not yaml is an error with a line`() {
        val error = invalid("project: Demo\nrepos: [\n").first()
        assertNotEquals(null, error.line)
        assertEquals("", error.field)
    }

    @Test fun `an empty file is an error`() = assertEquals("The file is empty.", invalid("").single().message)

    @Test fun `every problem is reported at once`() =
        assertEquals(listOf("folders.e2e.repo", "folders.e2e.path"), invalid(yaml(folderRepo = "missing", path = "../x")).map { it.field })

    @Test fun `names that become folders on disk are checked`() =
        assertEquals("repos.../x", invalid("project: P\nrepos:\n  ../x: { url: u, branch: b }\nfolders: {}").single().field)

    @Test fun `environment is checked`() {
        fun env(body: String) = invalid("project: P\nrepos: {}\nfolders: {}\nenvironments:\n  local: { $body }").single()
        assertEquals("environments.local.folder", env("folder: nope, start: x").field)
        assertEquals("environments.local", env("confirm: true").field)
        assertContains(env("start: x, timeout: soon").message, "10m")
        assertEquals("environments.local.ready", env("start: x, ready: localhost").field)
        assertEquals("environments.local.confirm", env("start: x, confirm: maybe").field)
    }

    private val base = "project: P\nrepos: { r: { url: u, branch: b } }\nfolders:\n  app: { repo: r, use: app, pages: angular-routes, test_id: data-id }\n  t: { repo: r, use: tests, framework: playwright, run: x, trace: on }\nenvironments:\n  local: { start: up }\n  stage: { url: 'https://stage.example.com', confirm: true }\n"

    @Test fun `reads marks, saved runs and links`() {
        val config = ok(base + """
            flaky_tests:
              - { test: A.x, note: slow network }
            known_failures:
              - { test: A.y, note: DEMO-12 }
            presets:
              - { name: Nightly run, tests: t, environment: local, branches: { app: develop }, schedule: "02:30", days: [mon, fri] }
              - { name: Quick, tests: t }
            coverage_links:
              - { test: A.x, page: /cart }
        """.trimIndent())
        assertEquals(listOf(FlakyMark("A.x", "slow network")), config.flakyTests)
        assertEquals(listOf(KnownFailure("A.y", null, "DEMO-12")), config.knownFailures)
        assertEquals(Preset("Nightly run", "t", "local", mapOf("app" to "develop"), LocalTime.of(2, 30), setOf(DayOfWeek.MONDAY, DayOfWeek.FRIDAY)), config.presets.first())
        assertEquals(null, config.presets.last().schedule)
        assertEquals(listOf(CoverageLink("A.x", "/cart")), config.coverageLinks)
        assertEquals("data-id", config.folders.getValue("app").testId)
        assertEquals(true, config.folders.getValue("t").traceAlways)
    }

    @Test fun `saved runs are checked`() {
        fun preset(body: String) = invalid(base + "presets:\n  - { $body }").single()
        assertEquals("presets.0.tests", preset("name: N, tests: app").field)
        assertEquals("presets.0.environment", preset("name: N, tests: t, environment: x").field)
        assertEquals("presets.0.branches", preset("name: N, tests: t, branches: { zzz: main }").field)
        assertEquals("presets.0.schedule", preset("name: N, tests: t, schedule: noon").field)
        assertEquals("presets.0.days", preset("name: N, tests: t, schedule: '02:00', days: [someday]").field)
        assertContains(preset("name: N, tests: t, environment: stage, schedule: '02:00'").message, "confirmation")
    }

    @Test fun `commands can be lists, and variables, services and conditions are read`() {
        val config = ok("""
            project: P
            repos: { r: { url: u, branch: b } }
            env: { TZ: UTC, PORT: 8080, EMPTY: }
            folders:
              api: { repo: r, use: app, build: [npm ci, "test -f x || make"] }
              t: { repo: r, use: tests, framework: playwright, run: x, before: ./seed.sh, after: ./clean.sh, timeout: 20m, max_failures: 5, env: { LOCALE: pl } }
            environments:
              local:
                start: up
                ready: [http://localhost:1/a, tcp://localhost:5432]
                ready_text: Started
                ready_status: 401
                services: { mail: { folder: api, start: mailpit, ready: tcp://localhost:1025 } }
        """.trimIndent())
        assertEquals(mapOf("TZ" to "UTC", "PORT" to "8080", "EMPTY" to ""), config.env)
        assertEquals("npm ci && { test -f x || make\n}", config.folders.getValue("api").build)
        val tests = config.folders.getValue("t")
        assertEquals(listOf("./seed.sh", "./clean.sh", "20m", "5", "pl"), listOf(tests.before, tests.after, "${tests.timeout}", "${tests.maxFailures}", tests.env["LOCALE"]))
        val local = config.environments.getValue("local")
        assertEquals(listOf("http://localhost:1/a", "tcp://localhost:5432"), local.ready)
        assertEquals(Triple("Started", 401, "mailpit"), Triple(local.readyText, local.readyStatus, local.services.getValue("mail").start))
        assertEquals(listOf("./seed.sh", "./clean.sh", "LOCALE=pl", "mailpit", "TZ=UTC"), config.commands().filter { it in setOf("./seed.sh", "./clean.sh", "LOCALE=pl", "mailpit", "TZ=UTC") })
    }

    @Test fun `wrong variables, services and conditions are explained`() {
        fun env(body: String) = invalid("project: P\nrepos: {}\nfolders: {}\nenvironments:\n  local: { start: x, $body }").single().let { it.field to it.message }
        assertEquals("environments.local.env" to "Runner sets RUNNER_URL itself.", env("env: { RUNNER_URL: x }"))
        assertEquals("environments.local.env" to "\"a-b\" is not a name of a variable.", env("env: { a-b: x }"))
        assertEquals("environments.local.ready", env("ready: 'tcp://localhost'").first)
        assertEquals("environments.local.ready_status", env("ready_status: ok").first)
        assertEquals("environments.local.services.db" to "Unknown field \"url\".".let { it }, env("services: { db: { start: y, url: 'http://x' } }").let { it.first.substringBeforeLast(".url") to it.second })
        assertEquals("environments.local.services.db.start", env("services: { db: { ready: 'tcp://localhost:1' } }").first)
    }

    @Test fun `coverage has its own settings`() {
        assertEquals(CoverageConfig(), ok(base).coverage)
        assertEquals(CoverageConfig("code", listOf("old_page"), "@page:{page}", false, listOf("doc/**/*.md"), "R\\d+"),
            ok(base + "coverage: { tests: code, exclude: old_page, tag: '@page:{page}', elements: false, rules: [doc/**/*.md], rule_id: 'R\\d+' }").coverage)
        fun wrong(body: String) = invalid(base + "coverage: { $body }").single().field
        assertEquals(listOf("coverage.tests", "coverage.tag", "coverage.rule_id", "coverage.test"), listOf("tests: all", "tag: page", "rule_id: '['", "test: list").map(::wrong))
    }
}
