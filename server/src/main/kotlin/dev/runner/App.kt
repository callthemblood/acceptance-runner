package dev.runner

import dev.runner.env.EnvironmentManager
import dev.runner.env.HttpProbe
import dev.runner.git.GitClient
import dev.runner.check.Doctor
import dev.runner.mobile.Appium
import dev.runner.mobile.Devices
import dev.runner.mobile.Tools
import dev.runner.process.ProcessRunner
import dev.runner.run.RunExecutor
import dev.runner.run.RunQueue
import dev.runner.run.Scheduler
import dev.runner.run.TraceViewer
import dev.runner.store.Database
import dev.runner.store.ProjectStore
import dev.runner.store.Retention
import dev.runner.store.RunStore
import java.nio.file.Path

/** Everything the server works with. [home] holds all of Runner's data. */
class App(val home: Path, computer: Map<String, String> = System.getenv()) : AutoCloseable {
    private val database = Database(home.resolve("runner.db"))
    val processes = ProcessRunner()
    val git = GitClient(home, processes)
    val projects = ProjectStore(database)
    val runs = RunStore(database)
    val tools = Tools(processes, computer)
    val devices = Devices(tools)
    val appium = Appium(home, tools, processes)
    val queue = RunQueue(runs, projects, RunExecutor(home, git, EnvironmentManager(processes, HttpProbe()), processes, runs, devices, appium, computer))
    val doctor = Doctor(git, tools, devices, appium)
    val retention = Retention(home, runs)
    val scheduler = Scheduler(projects, queue)
    val traces = TraceViewer(home, processes)

    override fun close() = database.close()
}
