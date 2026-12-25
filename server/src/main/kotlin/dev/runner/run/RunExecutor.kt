package dev.runner.run

import dev.runner.config.EnvironmentConfig
import dev.runner.config.FolderConfig
import dev.runner.config.FolderUse
import dev.runner.config.ProjectConfig
import dev.runner.config.StartMode
import dev.runner.env.ComposeProject
import dev.runner.env.EnvironmentException
import dev.runner.env.EnvironmentManager
import dev.runner.env.StartedEnvironment
import dev.runner.evidence.Evidence
import dev.runner.evidence.EvidenceFiles
import dev.runner.evidence.FailureKind
import dev.runner.evidence.TraceReader
import dev.runner.coverage.TestSources
import dev.runner.git.GitClient
import dev.runner.git.GitException
import dev.runner.mobile.Appium
import dev.runner.mobile.AppiumServer
import dev.runner.mobile.DeviceException
import dev.runner.mobile.Devices
import dev.runner.process.CommandSpec
import dev.runner.process.ProcessRunner
import dev.runner.process.SecretMask
import dev.runner.process.awaitOrStop
import dev.runner.store.RunStore
import dev.runner.store.delete
import dev.runner.tests.JUnitReport
import dev.runner.tests.ListProgress
import dev.runner.tests.ReportException
import dev.runner.tests.Selection
import dev.runner.tests.TestCommand
import dev.runner.tests.TestCounts
import dev.runner.tests.TestResult
import dev.runner.tests.TestStatus
import dev.runner.tests.frameworkOf
import dev.runner.tests.withoutNumber
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.createParentDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

sealed interface RunEvent {
    data class StageChanged(val state: StageState) : RunEvent
    /** [source] is `tests` or `application`; [n] is the number of the line in that log, from 0. */
    data class Log(val source: String, val n: Int, val line: String) : RunEvent
    data class Progress(val passed: Int, val failed: Int, val skipped: Int, val total: Int?) : RunEvent
    data class Finished(val status: RunStatus, val reason: String?) : RunEvent
}

/** Ends the run with the status ERROR and this reason. */
private class RunFailed(message: String) : Exception(message)

class RunExecutor(
    private val home: Path,
    private val git: GitClient,
    private val environments: EnvironmentManager,
    private val processes: ProcessRunner,
    private val store: RunStore,
    private val devices: Devices,
    private val appium: Appium,
    /** Where values for `secrets` come from, besides the env_file. */
    private val computer: Map<String, String> = System.getenv(),
) : RunWork {
    /** Paths in [config] such as env_file are relative to [configDir]. Cancelling the coroutine stops the run; what it started is stopped first. */
    override suspend fun execute(run: Run, config: ProjectConfig, configDir: Path, emit: (RunEvent) -> Unit): Run =
        withContext(Dispatchers.IO) { Execution(run, config, configDir, emit).perform() }

    /** For a run that was interrupted because Runner closed. */
    override suspend fun cleanUp(run: Run, config: ProjectConfig?, configDir: Path): Unit = withContext(Dispatchers.IO) {
        val work = work(run.id)
        if (config != null && work.exists()) try {
            Execution(run, config, configDir) {}.cleanUpEnvironment()
        } catch (e: Exception) {
            LOG.warn("The environment of run {} could not be stopped: {}", run.id, e.message)
        }
        if (work.exists()) ComposeProject(run.id, work.toRealPath().resolve(".runner"), processes).let { it.tearDown(it.variables(emptyMap())) {} }
        delete(work)
        Unit
    }

    private fun work(id: Long) = home.resolve("work/$id")

    private inner class Execution(private var run: Run, private val config: ProjectConfig, private val configDir: Path, private val emit: (RunEvent) -> Unit) {
        private val work = work(run.id).createDirectories().toRealPath()
        private val output = home.resolve("runs/${run.id}").createDirectories().toRealPath()
        private val log = RunLog(output, emit)
        private var mask = SecretMask(emptyList())
        private val folders by lazy { run.refs.associate { it.folder to (config.folders[it.folder] ?: throw RunFailed("Folder ${it.folder} is no longer in runner.yaml.")) } }
        private val environment: EnvironmentConfig? by lazy { run.environment?.let { config.environments[it] ?: throw RunFailed("Environment $it is no longer in runner.yaml.") } }
        private val copies by lazy { Copies.plan(work, run.refs.map { it to folders.getValue(it.folder) }) }
        private val compose = ComposeProject(run.id, work.resolve(".runner").createDirectories(), processes)
        private var started: StartedEnvironment? = null
        /** Follows Playwright's lines. Null for other frameworks and before the tests. */
        private var list: ListProgress? = null
        private var begun: Begun? = null
        private var server: AppiumServer? = null
        /** For the tests: the device and where Appium answers. */
        private var device = emptyMap<String, String>()

        suspend fun perform(): Run {
            store.update(run.copy(status = RunStatus.RUNNING).also { run = it })
            val (status, reason) = try {
                steps()
            } catch (_: CancellationException) {
                withContext(NonCancellable) { saveUnfinished() }
                Verdict(RunStatus.STOPPED, null)
            } catch (e: Throwable) {
                // Also when memory ran out: whatever was started must be stopped below.
                val expected = e is RunFailed || e is GitException || e is EnvironmentException || e is ReportException || e is DeviceException
                if (!expected) LOG.error("Run ${run.id} failed inside Runner", e)
                Verdict(RunStatus.ERROR, mask.apply(compose.refusal() ?: if (expected) e.message!! else "Runner itself failed: ${e.message ?: e.javaClass.simpleName}"))
            }
            withContext(NonCancellable) {
                server?.stop()
                started?.stop()
                compose.tearDown(compose.variables(computerPath())) { log.write(APPLICATION_LOG, it) }
                log.close()
                if (!delete(work)) LOG.warn("Some files in {} could not be deleted", work)
                run = run.copy(status = status, reason = reason, stages = run.stages.ended(), finishedAt = Instant.now().truncatedTo(ChronoUnit.MILLIS))
                store.update(run)
                emit(RunEvent.Finished(status, reason))
            }
            return run
        }

        private suspend fun steps(): Verdict {
            val environment = environment
            val tests = folders.getValue(run.testsFolder)
            stage(Stage.BRANCHES) {
                mask = SecretMask(folders.values.flatMap { settings(it.envFile, it.secrets).hidden } + environment?.let { settings(it.envFile, it.secrets).hidden }.orEmpty())
                checkOut()
            }

            val builds = folders.filter { it.value.use == FolderUse.APP && it.value.build != null }
            if (builds.isEmpty()) skip(Stage.BUILD)
            else stage(Stage.BUILD) { for ((key, folder) in builds) command("build command of $key", folder.build!!, key, APPLICATION_LOG) }

            if (environment?.start == null) skip(Stage.STARTUP)
            else stage(Stage.STARTUP) {
                log.write(APPLICATION_LOG, "$ ${mask.apply(environment.start)}")
                started = environments.start(compose, environment, environmentDir(), environmentVariables(), mask) { log.write(APPLICATION_LOG, it) }
            }

            val reportDir = output.resolve("report").createDirectories()
            val command = frameworkOf(tests.framework!!).command(tests, run.selection, reportDir, run.target)
            val dir = directory(run.testsFolder)
            // Reports that came with the repository say nothing about this run.
            val before = findFiles(dir, command.resultsGlob).associateWith { it.getLastModifiedTime() }
            fun reports() = findFiles(dir, command.resultsGlob).filter { it.getLastModifiedTime() != before[it] }
            begun = Begun(tests, dir, reportDir, ::reports)

            var code = 0
            val rounds = mutableListOf<TestResult>()
            var testsStart = Instant.now()
            stage(Stage.TESTS) {
                tests.install?.let { command("install command of ${run.testsFolder}", it, run.testsFolder, TESTS_LOG) }
                if (tests.framework == "appium") prepareDevice(tests)
                testsStart = Instant.now()
                if (run.times == 1 || tests.framework == "playwright") code = runTests(tests, command, ::reports)
                else repeat(run.times) { round ->
                    log.write(TESTS_LOG, "Round ${round + 1} of ${run.times}")
                    code = maxOf(code, runTests(tests, command, ::reports))
                    val files = reports()
                    if (files.any { JUnitReport.isOlderThan(it, testsStart) }) throw RunFailed(CACHED)
                    rounds += JUnitReport.read(files)
                    // Without its reports a build tool does not take the next round for done already.
                    files.forEach { it.deleteIfExists() }
                }
            }
            run = run.copy(exitCode = code)
            var results = emptyList<LabeledResult>()
            stage(Stage.REPORT) {
                compose.refusal()?.let { throw RunFailed(it) }
                if (reports().any { JUnitReport.isOlderThan(it, testsStart) }) {
                    throw RunFailed(CACHED)
                }
                val read = numbered(rounds).ifEmpty { JUnitReport.read(reports()) }.ifEmpty { list?.results().orEmpty() }
                results = save(finished(read), begun!!)
                run = run.copy(expectedTests = expectedTests(read.size, results))
            }
            if (run.times > 1) return Verdict.ofStability(results, run.times)
            return Verdict.of(code, results, run.expectedTests, store.fewerThanBefore(run, code, results.size))
        }

        private suspend fun prepareDevice(tests: FolderConfig) {
            val found = devices.prepare(run.target) { log.write(TESTS_LOG, it) }
            log.write(TESTS_LOG, "Testing on ${found.name}")
            // Someone who has an Appium of their own says so in the env_file.
            val url = settings(tests.envFile, tests.secrets).values["APPIUM_URL"] ?: appium.start { log.write(APPLICATION_LOG, "[appium] $it") }.also { server = it }.url
            device = devices.variables() + mapOf("RUNNER_TARGET" to found.id, "RUNNER_DEVICE" to found.name, "RUNNER_PLATFORM" to found.platform, "APPIUM_URL" to url)
        }

        private fun numbered(rounds: List<TestResult>): List<TestResult> {
            val seen = mutableMapOf<String, Int>()
            return rounds.map { val n = seen.merge(it.name, 1, Int::plus)!!; if (n == 1) it else it.copy(name = "${it.name} #$n") }
        }

        /** Without the tests that Playwright only calls skipped because they never got their turn. */
        private fun finished(read: List<TestResult>): List<TestResult> {
            val missed = list?.didNotRun ?: 0
            if (missed == 0) return read
            val skipped = read.filter { it.status == TestStatus.SKIPPED }.sortedByDescending { it.unexplained }.take(missed).toSet()
            return read.filter { it !in skipped }
        }

        /** The number of tests there should have been, if fewer have a result. */
        private fun expectedTests(reported: Int, results: List<LabeledResult>): Int? {
            val selection = run.selection
            val all = if (selection is Selection.Names) {
                val playwright = begun!!.tests.framework == "playwright"
                fun plain(name: String) = if (playwright) name.replace(Regex("""^\[[^]]*] › """), "").replace(Regex(" #\\d+$"), "") else name.replace(Regex("""(\.\[|\s*\(|\[| #\d+$).*$"""), "")
                val ran = results.mapTo(mutableSetOf()) { plain(it.result.name) }
                maxOf(results.size + selection.names.map(::plain).distinct().count { it !in ran }, selection.names.size * selection.times)
            } else if (list?.total != null) 0 else store.lastComplete(run, sameTests = true)?.let { store.results(it.id).size } ?: 0
            return maxOf(all, reported, list?.total ?: 0).takeIf { it > results.size }
        }

        /** Keeps the results of the tests that had finished before Stop. */
        private fun saveUnfinished() {
            val begun = begun ?: return
            try {
                val read = begun.reports().flatMap { file -> runCatching { JUnitReport.read(listOf(file)) }.getOrDefault(emptyList()) }
                    .ifEmpty { list?.results().orEmpty() }
                val finished = finished(read)
                if (finished.isEmpty()) return
                save(finished, begun)
                val all = list?.total ?: store.lastComplete(run)?.takeIf { run.selection is Selection.All }?.let { store.results(it.id).size }
                run = run.copy(expectedTests = all?.takeIf { it > finished.size })
            } catch (e: Exception) {
                LOG.warn("The results of stopped run {} could not be kept: {}", run.id, e.message)
            }
        }

        private fun save(read: List<TestResult>, begun: Begun): List<LabeledResult> {
            // Evidence is an extra. Results never depend on it.
            val evidence = try { evidence(read, begun) } catch (e: Exception) { LOG.warn("The evidence of run ${run.id} could not be read", e); emptyMap() } catch (e: OutOfMemoryError) { LOG.warn("The evidence of run ${run.id} is too large", e); emptyMap() }
            store.saveEvidence(run.id, evidence.mapKeys { mask.apply(it.key) })
            // The files are as the tests wrote them, and may hold secrets.
            delete(begun.reportDir.resolve(EVIDENCE))
            val results = keepAttachments(read, begun.tests, begun.dir, begun.reportDir).map(::masked)
            if (run.times > 1) {
                // The same test on the same commits, now green and now red, is flaky by definition.
                val passed = results.filter { it.status == TestStatus.PASSED }.mapTo(mutableSetOf()) { it.name.withoutNumber() }
                return results.map { r ->
                    val failed = r.status == TestStatus.FAILED
                    LabeledResult(r, if (!failed) null else if (r.name.withoutNumber() in passed) FailureLabel.FLAKY else FailureLabel.NEW, if (failed) FailureKind.of(r.cause, r.details, evidence[r.name]) else null)
                }.also { store.saveResults(run.id, it) }
            }
            return FailureClassifier(store).label(run, config, results, sameApplication = config.startsApplication(run)).map { (result, label) ->
                LabeledResult(result, label, if (result.status == TestStatus.FAILED) FailureKind.of(result.cause, result.details, evidence[result.name]) else null)
            }.also { store.saveResults(run.id, it) }
        }

        private fun evidence(results: List<TestResult>, begun: Begun): Map<String, Evidence> {
            val written = EvidenceFiles.read(begun.reportDir.resolve(EVIDENCE))
            val cases by lazy { TestSources.find(begun.dir) }
            return results.mapNotNull { result ->
                // With retries the last trace is the one that decided.
                val trace = result.attachments.lastOrNull { it.endsWith("trace.zip") }?.let(Path::of)?.takeIf { it.isRegularFile() && isBelow(it, work) }
                val found = trace?.let(TraceReader::read) ?: written[result.name] ?: written[result.name.replace(Regex("""(\(.*\))?(\[\d+])?$"""), "")]
                val failed = result.status == TestStatus.FAILED
                val full = if (failed && found?.steps.isNullOrEmpty()) {
                    TestSources.steps(cases, result.name).takeIf { it.isNotEmpty() }?.let { (found ?: Evidence()).copy(steps = it, source = "code") } ?: found
                } else found
                full?.let { result.name to masked(if (failed) it else it.copy(steps = emptyList(), console = emptyList())) }
            }.toMap()
        }

        private fun masked(e: Evidence) = e.copy(
            url = e.url?.let(mask::apply), steps = e.steps.map { it.copy(text = mask.apply(it.text)) }, pages = e.pages.map { it.copy(url = mask.apply(it.url)) },
            failedRequests = e.failedRequests.map { it.copy(url = mask.apply(it.url), error = it.error?.let(mask::apply)) }, console = e.console.map { mask.apply(it).take(MAX_CAUSE) },
        )

        // Branches and folders

        private suspend fun checkOut() {
            val repos = run.refs.map { config.repos.getValue(folders.getValue(it.folder).repo) }.distinct()
            repos.forEach { git.fetch(it.url) }
            run = run.copy(refs = run.refs.map { it.copy(sha = it.sha ?: git.resolve(url(it.folder), it.branch)) })
            store.update(run)
            for (ref in run.refs) log.write(APPLICATION_LOG, "${ref.folder}: ${ref.branch} at ${ref.sha!!.take(10)}")
            for ((copy, refs) in run.refs.groupBy { copies.getValue(it.folder) }) git.checkout(url(refs.first().folder), refs.first().sha!!, copy)
            for (ref in run.refs) {
                val dir = directory(ref.folder)
                if (!dir.isDirectory() || !isBelow(dir, copies.getValue(ref.folder))) {
                    throw RunFailed("Folder ${folders.getValue(ref.folder).path} does not exist on branch ${ref.branch}.")
                }
            }
            for ((key, folder) in folders) copyEnvFile(folder.envFile, directory(key))
            environment?.let { if (it.start != null) copyEnvFile(it.envFile, environmentDir()) }
        }

        private fun url(folder: String) = config.repos.getValue(folders.getValue(folder).repo).url
        private fun directory(folder: String): Path = copies.getValue(folder).resolve(folders.getValue(folder).path.trim('/')).normalize()
        private fun environmentDir(): Path = environment?.folder?.let { key ->
            if (key !in folders) throw RunFailed("The environment uses folder $key, which is not in this run.")
            directory(key)
        } ?: work

        // Settings

        private inner class Settings(val values: Map<String, String>, val hidden: List<String>)

        private fun settings(envFile: String?, secrets: List<String>): Settings {
            val fromFile = envFile?.let(::envPath)?.let { path ->
                if (!path.isRegularFile()) throw RunFailed("The settings file $path was not found.")
                EnvFile.parse(path.readText())
            }.orEmpty()
            val named = secrets.associateWith {
                (fromFile[it] ?: computer[it])?.ifEmpty { null } ?: throw RunFailed("The secret $it has no value. Set it in the env_file or where you start Runner.")
            }
            return Settings(fromFile + named, EnvFile.secretValues(fromFile) + named.values)
        }

        private fun envPath(file: String): Path =
            if (file.startsWith("~/")) Path.of(System.getProperty("user.home"), file.drop(2)) else configDir.resolve(file).normalize()

        /** A fresh copy of a repository never has this file, and many applications read it themselves. */
        private fun copyEnvFile(file: String?, dir: Path) {
            val target = dir.resolve(".env")
            if (file != null && !Files.exists(target, java.nio.file.LinkOption.NOFOLLOW_LINKS)) Files.copy(envPath(file), target)
        }

        private fun common(): Map<String, String> = buildMap {
            put("RUNNER_RUN_ID", run.id.toString())
            for (key in folders.keys) put("RUNNER_DIR_" + key.uppercase().replace(Regex("[^A-Z0-9]"), "_"), directory(key).toString())
            environment?.url?.let { put("RUNNER_URL", it) }
            run.target?.let { put("RUNNER_TARGET", it) }
            putAll(device)
        }
        private fun computerPath() = mapOf("PATH" to computer["PATH"].orEmpty().ifEmpty { System.getenv("PATH").orEmpty() })
        private fun variables(folder: FolderConfig) = compose.variables(computerPath() + settings(folder.envFile, folder.secrets).values + common())
        private fun environmentVariables(): Map<String, String> = environment!!.let { env ->
            val folder = env.folder?.let(folders::get)?.let { settings(it.envFile, it.secrets).values }.orEmpty()
            compose.variables(computerPath() + folder + settings(env.envFile, env.secrets).values + common())
        }

        suspend fun cleanUpEnvironment() {
            val env = environment
            val begun = run.stages.any { it.stage == Stage.STARTUP && it.status != StageStatus.WAITING && it.status != StageStatus.SKIPPED }
            if (env != null && begun && environmentDir().exists()) environments.cleanUp(env, environmentDir(), environmentVariables())
        }

        // Commands

        private suspend fun command(name: String, command: String, folder: String, source: String) {
            log.write(source, "$ ${mask.apply(command)}")
            val code = processes.start(CommandSpec(command, directory(folder), variables(folders.getValue(folder))), mask) { log.write(source, it) }.awaitOrStop()
            if (code != 0) throw RunFailed("The $name ended with code $code.")
        }

        private suspend fun runTests(tests: FolderConfig, command: TestCommand, reports: () -> List<Path>): Int = coroutineScope {
            val list = if (tests.framework == "playwright") ListProgress() else null
            this@Execution.list = list
            fun show(counts: TestCounts) = emit(RunEvent.Progress(counts.passed, counts.failed, counts.skipped, counts.total))
            log.write(TESTS_LOG, "$ ${mask.apply(command.command)}")
            val process = processes.start(CommandSpec(command.command, directory(run.testsFolder), command.defaults + variables(tests) + command.env + ("RUNNER_EVIDENCE_DIR" to output.resolve("report/$EVIDENCE").createDirectories().toString())), mask) { line ->
                log.write(TESTS_LOG, line)
                list?.read(line)?.let(::show)
            }
            // Other frameworks write a report file for each class as soon as it is done.
            val watcher = if (list == null) launch {
                val watch = ReportWatch(reports)
                while (true) { delay(1.seconds); watch.changed()?.let(::show) }
            } else null
            val code = process.awaitOrStop()
            watcher?.cancelAndJoin()
            if (list == null) ReportWatch(reports).changed()?.let(::show)
            code
        }

        // Results

        private fun masked(result: TestResult) = result.copy(
            name = mask.apply(result.name), cause = result.cause?.let(mask::apply)?.take(MAX_CAUSE), details = result.details?.replace("$work/", "")?.let(mask::apply)?.take(MAX_DETAILS),
        )

        /** Copies the files of failed tests next to the logs and gives their paths there. */
        private fun keepAttachments(results: List<TestResult>, tests: FolderConfig, dir: Path, reportDir: Path): List<TestResult> {
            val failed = results.filter { it.status == TestStatus.FAILED }
            val artifacts = tests.artifacts?.let { findFiles(dir, it) }.orEmpty().groupBy { file ->
                val path = plain(dir.relativize(file).toString())
                fun mentions(text: String) = plain(text).let { it.isNotEmpty() && it in path }
                failed.filter { mentions(it.name.withoutNumber().substringAfterLast(" › ").substringAfterLast('.')) }
                    // Two classes may have a method of the same name.
                    .maxWithOrNull(compareBy({ mentions(it.name.substringBeforeLast('.').substringAfterLast('.')) }, { it.name.length })) ?: failed.singleOrNull()
            }
            return results.mapIndexed { i, result ->
                if (result.status != TestStatus.FAILED) return@mapIndexed result.copy(attachments = emptyList())
                val files = (result.attachments.map(Path::of) + artifacts[result].orEmpty())
                    // The report is written by the tests, so it must not be able to publish other files of this computer.
                    .filter { it.isRegularFile() && (isBelow(it, work) || isBelow(it, reportDir)) }.distinctBy { it.toRealPath() }
                result.copy(attachments = files.mapIndexed { k, file ->
                    val path = "$i/$k/${file.name}"
                    Files.copy(file, output.resolve("files/$path").createParentDirectories())
                    path
                })
            }
        }
        private fun plain(text: String) = text.lowercase().filter { it.isLetterOrDigit() }

        // Stages

        private suspend fun stage(stage: Stage, block: suspend () -> Unit) {
            val start = TimeSource.Monotonic.markNow()
            show(StageState(stage, StageStatus.RUNNING))
            fun seconds() = start.elapsedNow().inWholeMilliseconds / 1000.0
            try {
                block()
            } catch (e: Exception) {
                if (e !is CancellationException) show(StageState(stage, StageStatus.FAILED, seconds()))
                throw e
            }
            show(StageState(stage, StageStatus.DONE, seconds()))
        }
        private fun skip(stage: Stage) = show(StageState(stage, StageStatus.SKIPPED))
        private fun show(state: StageState) {
            run = run.copy(stages = run.stages.map { if (it.stage == state.stage) state else it })
            store.update(run)
            emit(RunEvent.StageChanged(state))
        }
    }

    /** What is needed to read the results, from the moment the tests start. */
    private class Begun(val tests: FolderConfig, val dir: Path, val reportDir: Path, val reports: () -> List<Path>)

    private companion object {
        const val EVIDENCE = "evidence"
        const val CACHED = "The build tool gave earlier results from its cache instead of running the tests. For Gradle, add --rerun after the test task."
        val LOG = LoggerFactory.getLogger(RunExecutor::class.java)!!
        const val MAX_CAUSE = 1_000
        const val MAX_DETAILS = 50_000
    }
}

/** Whether the application came from the chosen commits, and not from an address where someone else deploys. */
fun ProjectConfig.startsApplication(run: Run): Boolean =
    if (run.environment == null) run.refs.any { folders[it.folder]?.start == StartMode.BY_TESTS } else environments[run.environment]?.start != null

/** Counts results in report files while the tests are still running. */
private class ReportWatch(private val reports: () -> List<Path>) {
    private val read = mutableMapOf<Path, Pair<Any, List<TestStatus>>>()
    private var last: TestCounts? = null

    fun changed(): TestCounts? {
        for (file in reports()) {
            val time = runCatching { file.getLastModifiedTime() }.getOrNull() ?: continue
            if (read[file]?.first == time) continue
            // The file may be half written. The next look will read it.
            val statuses = runCatching { JUnitReport.read(listOf(file)) }.getOrNull() ?: continue
            read[file] = time to statuses.map { it.status }
        }
        return TestCounts.of(read.values.flatMap { it.second }).takeIf { it != last && read.isNotEmpty() }?.also { last = it }
    }
}

/** Decides where each folder's repository is checked out. */
private object Copies {
    /**
     * A repository goes to `work/<id>/<repo>`, so that repositories find each other as neighbours.
     * Folders on one branch share it. Another branch of the same repository gets `<repo>+<folder>`, and the application keeps the plain name.
     */
    fun plan(work: Path, refs: List<Pair<FolderRef, FolderConfig>>): Map<String, Path> =
        refs.groupBy { it.second.repo }.flatMap { (repo, inRepo) ->
            val main = (inRepo.firstOrNull { it.second.use == FolderUse.APP } ?: inRepo.first()).first.branch
            inRepo.groupBy { it.first.branch }.flatMap { (branch, same) ->
                val copy = work.resolve(if (branch == main) repo else "$repo+${same.first().first.folder}")
                same.map { it.first.folder to copy }
            }
        }.toMap()
}
