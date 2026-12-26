package dev.runner.run

import dev.runner.config.ConfigFile
import dev.runner.config.FolderUse
import dev.runner.config.InvalidConfig
import dev.runner.config.Preset
import dev.runner.config.ProjectConfig
import dev.runner.config.commands
import dev.runner.config.commandsHash
import dev.runner.store.Project
import dev.runner.store.ProjectStore
import dev.runner.store.RunStore
import dev.runner.tests.Selection
import dev.runner.tests.TestStatus
import dev.runner.tests.withoutNumber
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Path
import java.time.Instant
import java.time.temporal.ChronoUnit

class CommandsNotApproved(val commands: List<String>, val hash: String) : Exception("runner.yaml has commands that are not approved yet.")
class ConfirmationRequired(environment: String) : Exception("Running against $environment needs a confirmation.")
class InvalidRequest(message: String) : Exception(message)
class NotFound(what: String) : Exception("$what not found.")

/** What the queue does with a run. */
interface RunWork {
    suspend fun execute(run: Run, config: ProjectConfig, configDir: Path, emit: (RunEvent) -> Unit): Run
    /** [config] is null when it can no longer be used. */
    suspend fun cleanUp(run: Run, config: ProjectConfig?, configDir: Path)
}

/** Runs one at a time, oldest first. The queue itself is in the database, so it survives a restart. */
class RunQueue(private val store: RunStore, private val projects: ProjectStore, private val work: RunWork) {
    private val events = RunEvents { id -> store.get(id)?.takeIf { !it.status.isActive }?.let { RunEvent.Finished(it.status, it.reason) } }
    private val added = Channel<Unit>(Channel.CONFLATED)
    private var current: Pair<Long, Job>? = null
    private var closed = false
    /** Runs whose end could not be stored. They wait for the next start of Runner. */
    private val unstored = mutableSetOf<Long>()

    fun submit(request: RunRequest): Run {
        val project = projects.get(request.projectId) ?: throw NotFound("Project")
        val config = ConfigFile(Path.of(project.configPath)).read().valid()
        val checked = check(request, config)
        val hash = config.commandsHash()
        if (projects.approvedCommands(project.id) != hash) throw CommandsNotApproved(config.commands(), hash)
        return store.create(checked).also { added.trySend(Unit) }
    }

    /** Runs again on the same commits: everything, or only [names]. */
    fun repeat(id: Long, names: List<String>?, confirmed: Boolean, times: Int = 1): Run {
        if (times !in 1..50) throw InvalidRequest("A test can be repeated up to 50 times.")
        val run = store.get(id) ?: throw NotFound("Run")
        return submit(RunRequest(
            run.projectId, run.refs.associate { it.folder to it.branch }, run.testsFolder, run.environment, if (names == null) run.selection else Selection.Names(names, times),
            confirmed, commits = run.refs.mapNotNull { ref -> ref.sha?.let { ref.folder to it } }.toMap(), origin = if (times > 1) "Stability check from run $id" else "Repeat of run $id", target = run.target, maxFailures = run.maxFailures.takeIf { names == null },
        ))
    }
    fun repeatFailed(id: Long, confirmed: Boolean): Run =
        repeat(id, store.results(id).filter { it.result.status == TestStatus.FAILED }.map { it.result.name }.ifEmpty { throw InvalidRequest("Run $id has no failed tests.") }, confirmed)

    fun submitPreset(projectId: Long, preset: Preset, confirmed: Boolean): Run =
        submit(RunRequest(projectId, preset.branches, preset.tests, preset.environment, confirmed = confirmed, origin = preset.name, target = preset.target, maxFailures = preset.maxFailures))

    /** Leaves a trace in History of a scheduled run that could not start. */
    fun refused(projectId: Long, preset: Preset, reason: String): Run {
        val wanted = RunRequest(projectId, preset.branches, preset.tests, preset.environment, confirmed = true, origin = preset.name, target = preset.target, maxFailures = preset.maxFailures)
        // With all its branches, so that Repeat starts what the schedule would have.
        val checked = try { projects.get(projectId)?.let { check(wanted, ConfigFile(Path.of(it.configPath)).read().valid()) } } catch (_: IOException) { null } catch (_: InvalidConfig) { null } catch (_: InvalidRequest) { null }
        val run = store.create(checked ?: wanted)
        end(run, RunStatus.ERROR, reason)
        return run
    }

    fun events(id: Long): Flow<RunEvent> = events.listen(id)

    /** Does nothing when the run has already ended. */
    @Synchronized fun stop(id: Long) {
        val active = current
        if (active?.first == id) return active.second.cancel()
        val run = store.get(id) ?: throw NotFound("Run")
        if (run.status == RunStatus.QUEUED) end(run, RunStatus.STOPPED, null)
    }

    /** For when Runner is closing: ends the active run with its application, and starts no other. */
    suspend fun close() {
        val (id, job) = synchronized(this) { closed = true; current } ?: return
        job.cancelAndJoin()
        store.get(id)?.takeIf { it.status == RunStatus.STOPPED }?.let { store.update(it.copy(status = RunStatus.INTERRUPTED, reason = CLOSED)) }
    }

    fun start(scope: CoroutineScope) {
        scope.launch {
            for (run in store.withStatus(RunStatus.RUNNING)) {
                val (config, dir) = usableConfig(run)
                guarded(run) { work.cleanUp(run, config, dir) }
                end(run, RunStatus.INTERRUPTED, CLOSED)
            }
            while (true) {
                val (id, job) = next(this) ?: run { added.receive(); null } ?: continue
                job.join()
                synchronized(this@RunQueue) {
                    current = null
                    // A stop can come before the first step. The queue must not take this run again.
                    try {
                        store.get(id)?.takeIf { it.status.isActive }?.let { end(it, RunStatus.STOPPED, null) }
                    } catch (e: Exception) {
                        LOG.error("The end of run $id could not be stored", e)
                        unstored += id
                    }
                }
            }
        }
    }

    @Synchronized private fun next(scope: CoroutineScope): Pair<Long, Job>? {
        if (closed) return null
        val run = store.withStatus(RunStatus.QUEUED).firstOrNull { it.id !in unstored } ?: return null
        val job = scope.launch { execute(run) }
        return (run.id to job).also { current = it }
    }

    private suspend fun execute(run: Run) {
        guarded(run) {
            val project = projects.get(run.projectId) ?: throw NotFound("Project")
            val path = Path.of(project.configPath)
            val config = ConfigFile(path).read().valid()
            if (projects.approvedCommands(project.id) != config.commandsHash()) {
                end(run, RunStatus.ERROR, "The commands in runner.yaml changed while this run was waiting. Start it again.")
            } else work.execute(run, config, path.parent) { events.emit(run.id, it) }
        }
    }

    private suspend fun guarded(run: Run, block: suspend () -> Unit) = try {
        block()
    } catch (_: CancellationException) {
        // Stopped.
    } catch (e: Throwable) {
        // Whatever goes wrong in one run, the next one must still get its turn.
        val expected = e is InvalidConfig || e is NotFound || e is IOException
        if (!expected) LOG.error("Run ${run.id} failed inside Runner", e)
        val reason = when { e is IOException -> "runner.yaml cannot be read: ${e.message}"; expected -> e.message; else -> "Runner itself failed: ${e.message ?: e.javaClass.simpleName}" }
        try { end(run, RunStatus.ERROR, reason) } catch (again: Exception) { LOG.error("The end of run ${run.id} could not be stored", again) }
    }

    private fun end(run: Run, status: RunStatus, reason: String?) {
        store.update(run.copy(status = status, reason = reason, stages = run.stages.ended(), finishedAt = Instant.now().truncatedTo(ChronoUnit.MILLIS)))
        events.emit(run.id, RunEvent.Finished(status, reason))
    }

    /** The configuration of an interrupted run, if its stop command may still be used. */
    private fun usableConfig(run: Run): Pair<ProjectConfig?, Path> {
        val project: Project = projects.get(run.projectId) ?: return null to Path.of("/")
        val path = Path.of(project.configPath)
        val config = try { ConfigFile(path).read().valid() } catch (_: IOException) { null } catch (_: InvalidConfig) { null }
        return config?.takeIf { it.commandsHash() == projects.approvedCommands(project.id) } to path.parent
    }

    private fun check(request: RunRequest, config: ProjectConfig): RunRequest {
        if (config.folders[request.testsFolder]?.use != FolderUse.TESTS) throw InvalidRequest("Folder ${request.testsFolder} is not used as tests.")
        val environment = request.environment?.let { config.environments[it] ?: throw InvalidRequest("Environment $it is not in runner.yaml.") }
        if (environment?.confirm == true && !request.confirmed) throw ConfirmationRequired(request.environment)
        if (request.selection is Selection.Names && request.selection.names.isEmpty()) throw InvalidRequest("Choose at least one test.")
        val used = config.folders.filter { (key, folder) -> folder.use == FolderUse.APP || key == request.testsFolder || key == environment?.folder }
        if (request.commits.isNotEmpty()) used.keys.firstOrNull { it !in request.commits }?.let {
            throw InvalidRequest("Folder $it was not part of that run, so it cannot be repeated on the same commits. Start a new run.")
        }
        val selection = (request.selection as? Selection.Names)?.let { it.copy(names = it.names.map(String::withoutNumber).distinct()) } ?: request.selection
        return request.copy(selection = selection, refs = used.mapValues { (key, folder) -> request.refs[key] ?: config.repos.getValue(folder.repo).branch }, commits = request.commits.filterKeys { it in used })
    }

    private companion object {
        const val CLOSED = "Runner was closed during this run."
        val LOG = LoggerFactory.getLogger(RunQueue::class.java)!!
    }
}
