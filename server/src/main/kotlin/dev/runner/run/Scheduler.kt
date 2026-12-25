package dev.runner.run

import dev.runner.config.ConfigFile
import dev.runner.config.InvalidConfig
import dev.runner.config.ParseResult
import dev.runner.config.Preset
import dev.runner.store.ProjectStore
import kotlinx.coroutines.delay
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.time.Duration.Companion.seconds

/** Starts saved runs at their time. A start that was missed, because the computer slept or Runner was closed, happens later if that is not too late. */
class Scheduler(private val projects: ProjectStore, private val queue: RunQueue, private val zone: ZoneId = ZoneId.systemDefault(), private val clock: () -> Instant = Instant::now) {
    suspend fun run() {
        while (true) {
            try { tick() } catch (e: Exception) { LOG.error("The schedule could not be checked", e) }
            delay(20.seconds)
        }
    }

    fun tick() {
        val now = clock()
        for (project in projects.list()) {
            val config = try { ConfigFile(Path.of(project.configPath)).read().parsed as? ParseResult.Ok } catch (_: IOException) { null } ?: continue
            // A saved run that was deleted or changed starts afresh, and nothing counts as missed.
            projects.keepPresetStarts(project.id, config.config.presets.filter { it.schedule != null }.map(::key))
            for (preset in config.config.presets) {
                if (preset.schedule == null) continue
                val key = key(preset)
                val last = projects.presetStart(project.id, key)
                val due = lastDue(preset, now)
                if (last == null) { projects.presetStarted(project.id, key, now); continue }
                if (due == null || due <= last) continue
                projects.presetStarted(project.id, key, now)
                if (Duration.between(due, now) <= LATEST) start(project.id, preset)
            }
        }
    }

    private fun key(preset: Preset) = "${preset.name} ${preset.schedule} ${preset.days.sorted().joinToString(",")}"

    private fun start(project: Long, preset: Preset) {
        try {
            queue.submitPreset(project, preset, confirmed = false)
        } catch (_: CommandsNotApproved) {
            queue.refused(project, preset, "The commands in runner.yaml have changed. Start a run by hand once to approve them.")
        } catch (e: InvalidRequest) {
            queue.refused(project, preset, e.message!!)
        } catch (e: ConfirmationRequired) {
            queue.refused(project, preset, e.message!!)
        } catch (e: InvalidConfig) {
            queue.refused(project, preset, e.message!!)
        }
    }

    private fun lastDue(preset: Preset, now: Instant): Instant? {
        val today = now.atZone(zone).toLocalDate()
        return (0L..7L).map { today.minusDays(it) }.filter { it.dayOfWeek in preset.days }.map { ZonedDateTime.of(it, preset.schedule, zone).toInstant() }.firstOrNull { it <= now }
    }

    /** The next start, for the page. */
    fun next(preset: Preset): Instant? {
        val time = preset.schedule ?: return null
        val now = clock()
        val today = now.atZone(zone).toLocalDate()
        return (0L..7L).map { today.plusDays(it) }.filter { it.dayOfWeek in preset.days }.map { ZonedDateTime.of(it, time, zone).toInstant() }.firstOrNull { it > now }
    }

    private companion object { val LATEST: Duration = Duration.ofHours(12); val LOG = LoggerFactory.getLogger(Scheduler::class.java)!! }
}
