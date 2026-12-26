package dev.runner.config

import java.time.DayOfWeek
import java.time.LocalTime
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

enum class FolderUse { APP, TESTS }

/** Who starts an application folder: an environment of the project, or the tests themselves. */
enum class StartMode { ENVIRONMENT, BY_TESTS }

data class RepoConfig(val url: String, val branch: String)

data class FolderConfig(
    val repo: String,
    val path: String = "/",
    val use: FolderUse,
    val build: String? = null,
    val start: StartMode = StartMode.ENVIRONMENT,
    val pages: String? = null,
    val framework: String? = null,
    val install: String? = null,
    val run: String? = null,
    val results: String? = null,
    val artifacts: String? = null,
    val pageObjects: String? = null,
    /** The attribute that names elements for tests, `data-testid` when absent. */
    val testId: String? = null,
    /** Playwright: record a trace of every test, so that the report has page loads and requests also of tests that passed. */
    val traceAlways: Boolean = false,
    /** Browsers or devices to choose from when starting a run. The tests get the chosen one in `RUNNER_TARGET`. */
    val targets: List<String> = emptyList(),
    /** Around the tests, for example to fill a database. [after] runs also when the tests failed or were stopped. */
    val before: String? = null,
    val after: String? = null,
    /** The tests are ended after this time. Without it only Stop ends them. */
    val timeout: Duration? = null,
    /** What New run suggests: end the tests after this many failures. */
    val maxFailures: Int? = null,
    val env: Map<String, String> = emptyMap(),
    val envFile: String? = null,
    val secrets: List<String> = emptyList(),
)

/** How to start one thing and how to see that it is ready. Without any `ready` setting, it is ready when [start] ends. */
data class EnvironmentConfig(
    val folder: String? = null,
    val start: String? = null,
    val stop: String? = null,
    /** Addresses that must all answer: `http://`, `https://` or `tcp://host:port`. */
    val ready: List<String> = emptyList(),
    /** The status that means ready, any success when null. */
    val readyStatus: Int? = null,
    /** A text that must appear in the output of [start]. */
    val readyText: String? = null,
    val timeout: Duration = 10.minutes,
    val url: String? = null,
    val confirm: Boolean = false,
    val env: Map<String, String> = emptyMap(),
    /** Started one after another before this one, and stopped after it. */
    val services: Map<String, EnvironmentConfig> = emptyMap(),
    val envFile: String? = null,
    val secrets: List<String> = emptyList(),
)

/** Without [cause] any failure of the test is known. */
data class KnownFailure(val test: String, val cause: String? = null, val note: String? = null)
data class FlakyMark(val test: String, val note: String? = null)
data class CoverageLink(val test: String, val page: String)

/** A saved run. [branches]: folder key to branch, others use the repository's default. With [schedule] it starts by itself. */
data class Preset(
    val name: String,
    val tests: String,
    val environment: String? = null,
    val branches: Map<String, String> = emptyMap(),
    val schedule: LocalTime? = null,
    val days: Set<DayOfWeek> = DayOfWeek.entries.toSet(),
    val target: String? = null,
    val maxFailures: Int? = null,
)

/** How the Coverage page finds tests and ties them to pages. */
data class CoverageConfig(
    /** `list` asks Playwright, `code` reads the test files. Null takes the list where there is one. */
    val tests: String? = null,
    /** Pages that need no tests, by path or name. `*` stands for anything. */
    val exclude: List<String> = emptyList(),
    /** The tag of a page's tests. `{page}` is the name of its folder or the last part of its address. */
    val tag: String = "@{page}",
    /** False for applications without test attributes. */
    val elements: Boolean = true,
    /** Documents that define rules, as patterns from the root of the repository. */
    val rules: List<String> = emptyList(),
    val ruleId: String = "[A-Z]{2,6}-\\d+",
)

data class ProjectConfig(
    val project: String,
    val repos: Map<String, RepoConfig>,
    val folders: Map<String, FolderConfig>,
    val environments: Map<String, EnvironmentConfig> = emptyMap(),
    val knownFailures: List<KnownFailure> = emptyList(),
    val flakyTests: List<FlakyMark> = emptyList(),
    val presets: List<Preset> = emptyList(),
    val coverageLinks: List<CoverageLink> = emptyList(),
    /** For all commands. Folders and environments can change them. */
    val env: Map<String, String> = emptyMap(),
    val coverage: CoverageConfig = CoverageConfig(),
)

/** [field] is a path of keys as in the file, for example `folders.e2e.run`. Empty when the whole file is wrong. */
data class ConfigError(val line: Int?, val field: String, val message: String)

sealed interface ParseResult {
    data class Ok(val config: ProjectConfig) : ParseResult
    data class Invalid(val errors: List<ConfigError>) : ParseResult
}
