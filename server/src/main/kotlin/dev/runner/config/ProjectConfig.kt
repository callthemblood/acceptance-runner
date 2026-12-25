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
    val envFile: String? = null,
    val secrets: List<String> = emptyList(),
)

data class EnvironmentConfig(
    val folder: String? = null,
    val start: String? = null,
    val stop: String? = null,
    val ready: String? = null,
    val timeout: Duration = 10.minutes,
    val url: String? = null,
    val confirm: Boolean = false,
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
)

/** [field] is a path of keys as in the file, for example `folders.e2e.run`. Empty when the whole file is wrong. */
data class ConfigError(val line: Int?, val field: String, val message: String)

sealed interface ParseResult {
    data class Ok(val config: ProjectConfig) : ParseResult
    data class Invalid(val errors: List<ConfigError>) : ParseResult
}
