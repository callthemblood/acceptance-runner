package dev.runner.run

import dev.runner.config.ConfigParser
import dev.runner.config.ParseResult
import dev.runner.config.ProjectConfig
import dev.runner.env.EnvironmentManager
import dev.runner.env.HttpProbe
import dev.runner.git.GitClient
import dev.runner.git.TestRepository
import dev.runner.mobile.Appium
import dev.runner.mobile.Devices
import dev.runner.mobile.Tools
import dev.runner.process.ProcessRunner
import dev.runner.store.Database
import dev.runner.store.RunStore
import dev.runner.tests.Selection
import dev.runner.tests.TestStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readLines
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

@Timeout(60)
class RunExecutorTest {
    @TempDir lateinit var temp: Path
    private lateinit var db: Database
    private lateinit var store: RunStore
    private lateinit var web: TestRepository
    private lateinit var e2e: TestRepository
    private val events = CopyOnWriteArrayList<RunEvent>()
    private val home get() = temp.resolve("home")
    /** Commands write here what the tests look at, since working copies are deleted. */
    private val out get() = temp.resolve("out")

    @BeforeTest fun open() {
        db = Database(home.resolve("runner.db")); store = RunStore(db)
        out.createDirectories()
        web = TestRepository(temp.resolve("web")).apply { commit("index.html" to "hello") }
        e2e = TestRepository(temp.resolve("e2e")).apply { tests(case("A.x")) }
    }
    @AfterTest fun close() = db.close()

    private fun case(name: String, inside: String = "") = "<testcase classname='${name.substringBefore('.')}' name='${name.substringAfter('.')}' time='1'>$inside</testcase>"
    private fun failed(name: String, cause: String = "Boom") = case(name, "<failure message='$cause'>$cause at line 1</failure>")
    /** Tests whose command writes this report, then runs [more]. */
    private fun TestRepository.tests(cases: String?, more: String = "", folder: String = "") = commit(
        "${folder}run.sh" to "echo running; ${if (cases == null) "" else "mkdir -p results; cat report.txt > results/r.xml;"} $more\n",
        "${folder}report.txt" to "<testsuite>${cases.orEmpty()}</testsuite>\n",
    )

    private fun config(web: String = "", e2e: String = "", rest: String = "", run: String = "sh run.sh") = parse(configText(web, e2e, "results: results/*.xml", rest, run))
    private fun configText(web: String = "", e2e: String = "", config: String, rest: String = "", run: String = "sh run.sh") = """
project: Demo
repos:
  web: { url: "${this.web.url}", branch: main }
  tests: { url: "${this.e2e.url}", branch: main }
folders:
  web: { repo: web, use: app$web }
  e2e: { repo: tests, use: tests, framework: selenium, run: "$run", $config$e2e }
$rest"""
    private fun parse(text: String) = assertIs<ParseResult.Ok>(ConfigParser.parse(text), "${ConfigParser.parse(text)}").config

    /** Programs that tests put here come before those of this computer. */
    private val bin get() = temp.resolve("bin").createDirectories()
    private fun program(name: String, script: String) = bin.resolve(name).apply { writeText("#!/bin/sh\n$script\n"); toFile().setExecutable(true) }
    private fun executor(): RunExecutor {
        val it = ProcessRunner()
        val tools = Tools(it, mapOf("PATH" to "$bin:${System.getenv("PATH")}"), temp)
        val devices = Devices(tools); val appium = Appium(home, tools, it)
        return RunExecutor(home, GitClient(home, it), EnvironmentManager(it, HttpProbe()), it, store, devices, appium, mapOf("API_TOKEN" to "tok-12345"))
    }
    private fun create(refs: Map<String, String> = mapOf("web" to "main", "e2e" to "main"), environment: String? = null, selection: Selection = Selection.All) =
        store.create(RunRequest(1, refs, "e2e", environment, selection))
    private fun execute(config: ProjectConfig, run: Run = create()): Run = runBlocking { executor().execute(run, config, temp) { events += it } }

    private fun Run.stage(stage: Stage) = stages.single { it.stage == stage }.status
    private fun log(run: Run, source: String) = home.resolve("runs/${run.id}/$source.log").readLines()

    @Test fun `all tests passed`() {
        val run = execute(config())
        assertEquals(RunStatus.PASSED to null, run.status to run.reason)
        assertEquals(run, store.get(run.id))
        assertEquals(listOf("A.x"), store.results(run.id).map { it.result.name })
        assertEquals(listOf(StageStatus.DONE, StageStatus.SKIPPED, StageStatus.SKIPPED, StageStatus.DONE, StageStatus.DONE), run.stages.map { it.status })
        assertEquals(web.git("rev-parse", "HEAD").trim(), run.refs.single { it.folder == "web" }.sha)
        assertFalse(home.resolve("work/${run.id}").exists())
        assertEquals(RunEvent.Finished(RunStatus.PASSED, null), events.last())
        assertContains(log(run, "tests"), "running")
        assertContains(events, RunEvent.Log("tests", 1, "running"))
        assertContains(events, RunEvent.Progress(passed = 1, failed = 0, skipped = 0, total = null))
    }

    @Test fun `a new failure fails the run`() {
        e2e.tests(case("A.x") + failed("A.y"), "exit 1")
        val run = execute(config())
        assertEquals(RunStatus.FAILED to "1 new failure.", run.status to run.reason)
        assertEquals(listOf(null, FailureLabel.NEW), store.results(run.id).map { it.label })
    }

    @Test fun `only known failures do not fail the run`() {
        e2e.tests(failed("A.y"), "exit 1")
        assertEquals(RunStatus.PASSED, execute(config(rest = "known_failures: [{ test: A.y, cause: Bo }]")).status)
    }

    @Test fun `no executed tests is not a success`() {
        e2e.tests(case("A.x", "<skipped/>"))
        assertEquals(RunStatus.FAILED to "No tests were executed.", execute(config()).let { it.status to it.reason })
        e2e.tests(null, "rm -rf results")
        assertEquals(RunStatus.FAILED to "No tests were executed.", execute(config()).let { it.status to it.reason })
    }

    @Test fun `a report that was in the repository does not count`() {
        e2e.commit("run.sh" to "exit 0", "results/old.xml" to "<testsuite>${case("A.x")}</testsuite>")
        assertEquals("No tests were executed.", execute(config()).reason)
    }

    @Test fun `the command failed but no test did`() {
        e2e.tests(case("A.x"), "exit 3")
        assertEquals(RunStatus.ERROR to "The test command ended with code 3, but no test failed.", execute(config()).let { it.status to it.reason })
    }

    @Test fun `a damaged report is an error`() {
        e2e.commit("run.sh" to "mkdir -p results; echo '<testsuite><testcase' > results/r.xml")
        val run = execute(config())
        assertEquals(RunStatus.ERROR, run.status)
        assertContains(run.reason!!, "r.xml")
    }

    @Test fun `a failed build stops the run before the tests`() {
        val run = execute(config(web = ", build: \"echo compiling; exit 2\""))
        assertEquals(RunStatus.ERROR to "The build command of web ended with code 2.", run.status to run.reason)
        assertEquals(listOf(StageStatus.FAILED, StageStatus.SKIPPED), listOf(run.stage(Stage.BUILD), run.stage(Stage.TESTS)))
        assertContains(log(run, "application"), "compiling")
        assertFalse(home.resolve("runs/${run.id}/tests.log").exists())
    }

    @Test fun `a failed install is an error`() =
        assertEquals("The install command of e2e ended with code 4.", execute(config(e2e = ", install: exit 4")).reason)

    @Test fun `a missing folder is named`() {
        web.branch("dev")
        val run = execute(config(web = ", path: test/acceptance"), create(mapOf("web" to "dev", "e2e" to "main")))
        assertEquals(RunStatus.ERROR to "Folder test/acceptance does not exist on branch dev.", run.status to run.reason)
        assertEquals(StageStatus.FAILED, run.stage(Stage.BRANCHES))
    }

    @Test fun `a missing branch is named`() =
        assertEquals("Branch \"nope\" was not found.", execute(config(), create(mapOf("web" to "nope", "e2e" to "main"))).reason)

    @Test fun `a folder that is a link out of the repository is refused`() {
        java.nio.file.Files.createSymbolicLink(web.dir.resolve("app"), out)
        web.commit()
        assertEquals("Folder app does not exist on branch main.", execute(config(web = ", path: app")).reason)
    }

    private val environment get() = "environments:\n  local: { folder: web, start: \"echo up; touch $out/started\", stop: \"pwd > $out/stopped\" }"

    @Test fun `stop during the tests ends them and the environment`() = runBlocking {
        e2e.tests(case("A.x"), "touch $out/testing; sleep 60")
        val run = create(environment = "local")
        val job = launch(Dispatchers.IO) { executor().execute(run, config(rest = environment), temp) { events += it } }
        while (!out.resolve("testing").exists()) delay(20)
        job.cancelAndJoin()
        val stopped = store.get(run.id)!!
        assertEquals(RunStatus.STOPPED, stopped.status)
        assertNotEquals(null, stopped.finishedAt)
        assertTrue(out.resolve("stopped").exists())
        assertFalse(home.resolve("work/${run.id}").exists())
        assertEquals(RunEvent.Finished(RunStatus.STOPPED, null), events.last())
    }

    @Test fun `the environment is up during the tests and stopped after a failure`() {
        e2e.tests(failed("A.x"), "test -e $out/started && ! test -e $out/stopped && echo environment is up")
        val run = execute(config(rest = environment), create(environment = "local"))
        assertEquals(StageStatus.DONE, run.stage(Stage.STARTUP))
        assertContains(log(run, "tests"), "environment is up")
        assertContains(log(run, "application"), "up")
        assertTrue(out.resolve("stopped").readText().trim().endsWith("work/${run.id}/web"))
    }

    @Test fun `repositories lie side by side, and each command knows where the folders are`() {
        e2e.tests(case("A.x"), "pwd > $out/pwd; env > $out/env; cat ../web/index.html > $out/web")
        val run = execute(config(rest = "environments: { stage: { url: 'https://stage.example.com' } }"), create(environment = "stage"))
        val work = home.toRealPath().resolve("work/${run.id}")
        assertEquals("$work/tests", out.resolve("pwd").readText().trim())
        assertEquals("hello", out.resolve("web").readText())
        val env = out.resolve("env").readLines()
        assertContains(env, "RUNNER_DIR_WEB=$work/web")
        assertContains(env, "RUNNER_DIR_E2E=$work/tests")
        assertContains(env, "RUNNER_URL=https://stage.example.com")
        assertEquals(StageStatus.SKIPPED, run.stage(Stage.STARTUP))
    }

    // One repository with several folders

    private fun oneRepo(start: String = "environment") = parse("""
project: Demo
repos:
  mono: { url: "${web.url}", branch: main }
folders:
  web: { repo: mono, path: /, use: app, start: $start, build: "pwd > $out/app" }
  e2e: { repo: mono, path: test/e2e, use: tests, framework: selenium, run: "sh run.sh", results: results/*.xml }
environments:
  local: { folder: web, start: "touch $out/started" }
""")

    @Test fun `folders on one branch share one copy`() {
        web.tests(case("A.x"), "pwd > $out/tests", folder = "test/e2e/")
        val run = execute(oneRepo())
        assertEquals(RunStatus.PASSED, run.status)
        assertEquals(1, run.refs.map { it.sha }.distinct().size)
        assertEquals("${out.resolve("app").readText().trim()}/test/e2e", out.resolve("tests").readText().trim())
    }

    @Test fun `tests from another branch get their own copy`() {
        web.tests(case("A.old"), folder = "test/e2e/")
        web.branch("fix"); web.tests(case("A.new"), "pwd > $out/tests", folder = "test/e2e/")
        val run = execute(oneRepo(), create(mapOf("web" to "main", "e2e" to "fix")))
        assertEquals(listOf("A.new"), store.results(run.id).map { it.result.name })
        assertEquals(2, run.refs.map { it.sha }.distinct().size)
        assertFalse(out.resolve("tests").readText().startsWith(out.resolve("app").readText().trim() + "/"))
        assertTrue(out.resolve("app").readText().trim().endsWith("/mono"))
    }

    @Test fun `no environment is started when the tests start the application`() {
        web.tests(case("A.x"), folder = "test/e2e/")
        assertEquals(StageStatus.SKIPPED, execute(oneRepo("by-tests")).stage(Stage.STARTUP))
        assertFalse(out.resolve("started").exists())
    }

    // Settings and secrets

    @Test fun `settings reach the command and secrets never reach the log or the database`() {
        temp.resolve("demo.env").writeText("PASSWORD=s3cret-value\nPORT=8080\n")
        e2e.tests(failed("A.x", "Wrong s3cret-value"), "cp .env $out/env; echo \$PASSWORD \$PORT \$API_TOKEN; test \$PASSWORD = s3cret-value && echo right")
        val run = execute(config(e2e = ", env_file: demo.env, secrets: [API_TOKEN]"))
        assertContains(log(run, "tests"), "*** 8080 ***")
        assertContains(log(run, "tests"), "right")
        assertContains(out.resolve("env").readText(), "PORT=8080")
        val result = store.results(run.id).single().result
        assertEquals("Wrong ***", result.cause)
        assertFalse("s3cret" in result.details!!)
    }

    @Test fun `an env file in the repository is not replaced`() {
        temp.resolve("demo.env").writeText("A=mine\n")
        e2e.commit(".env" to "A=theirs\n"); e2e.tests(case("A.x"), "cp .env $out/env")
        execute(config(e2e = ", env_file: demo.env"))
        assertEquals("A=theirs\n", out.resolve("env").readText())
    }

    @Test fun `missing settings stop the run at once`() {
        assertEquals("The settings file ${temp.resolve("none.env")} was not found.", execute(config(e2e = ", env_file: none.env")).reason)
        assertEquals("The secret NOT_SET has no value. Set it in the env_file or where you start Runner.", execute(config(e2e = ", secrets: [NOT_SET]")).reason)
    }

    // Attachments

    @Test fun `screenshots are kept with the test`() {
        val shot = "<system-out>[[ATTACHMENT|../shots/a.png]] [[ATTACHMENT|$out/private.txt]]</system-out>"
        out.resolve("private.txt").writeText("private")
        e2e.tests(case("A.x", "<failure message='m'/>$shot") + failed("ATest.pays now"), "mkdir -p shots other; echo png > shots/a.png; echo two > other/ATest.pays_now.png")
        val run = execute(config(e2e = ", artifacts: other"))
        val (first, second) = store.results(run.id).map { it.result.attachments.single() }
        assertEquals("a.png", first.substringAfterLast('/'))
        assertEquals("png\n", home.resolve("runs/${run.id}/files/$first").readText())
        assertEquals("two\n", home.resolve("runs/${run.id}/files/$second").readText())
    }

    @Test fun `chosen tests are passed to the command`() {
        e2e.tests(case("A.x"), "echo args \$@")
        val run = execute(config(run = "sh run.sh --tests {filter}"), create(selection = Selection.Names(listOf("A.x"))))
        assertContains(log(run, "tests"), "args --tests A.x")
        assertEquals(TestStatus.PASSED, store.results(run.id).single().result.status)
    }

    // The user's own containers, and results that are not from this run

    /** Puts a `docker` in front of the real one that writes down its calls. */
    private fun fakeDocker(): Map<String, String> {
        val bin = temp.resolve("bin").createDirectories()
        bin.resolve("docker").also { it.writeText("#!/bin/sh\necho \"\$COMPOSE_PROJECT_NAME: \$*\" >> $out/docker\n") }.toFile().setExecutable(true)
        return mapOf("PATH" to "$bin:${System.getenv("PATH")}")
    }
    private fun executeWith(computer: Map<String, String>, config: ProjectConfig, run: Run = create()) = runBlocking {
        ProcessRunner().let { RunExecutor(home, GitClient(home, it), EnvironmentManager(it, HttpProbe()), it, store, Devices(Tools(it)), Appium(home, Tools(it), it), computer) }.execute(run, config, temp) { events += it }
    }

    @Test fun `compose in any command stays in the project of the run and is taken down`() {
        e2e.tests(case("A.x"), "docker compose exec api true")
        val run = executeWith(fakeDocker(), config(web = ", build: docker compose build", e2e = ", install: docker compose pull"))
        assertEquals(RunStatus.PASSED, run.status)
        assertEquals(
            listOf("build", "pull", "exec api true", "-p runner-${run.id} down -v --remove-orphans --rmi local").map { "runner-${run.id}: compose $it" },
            out.resolve("docker").readLines(),
        )
    }

    @Test fun `a refused compose command is the reason of the error`() {
        val run = executeWith(fakeDocker(), config(web = ", build: docker compose -p shop down -v"))
        assertEquals(RunStatus.ERROR, run.status)
        assertContains(run.reason!!, "project name")
        assertFalse(out.resolve("docker").exists() && "shop" in out.resolve("docker").readText())
    }

    @Test fun `an interrupted run stops only an environment that was starting`() = runBlocking {
        val config = config(rest = environment)
        for ((status, stopped) in listOf(StageStatus.WAITING to false, StageStatus.RUNNING to true)) {
            val run = create(environment = "local").let { r -> r.copy(stages = r.stages.map { if (it.stage == Stage.STARTUP) it.copy(status = status) else it }) }
            home.resolve("work/${run.id}/web").createDirectories()
            executor().cleanUp(run, config, temp)
            assertEquals(stopped, out.resolve("stopped").exists())
            assertFalse(home.resolve("work/${run.id}").exists())
        }
    }

    @Test fun `playwright is told that it runs on its own`() {
        e2e.commit("run.sh" to "echo CI=\$CI > $out/ci; exit 1")
        fun playwright(more: String = "") = parse("project: Demo\nrepos:\n  tests: { url: \"${e2e.url}\", branch: main }\nfolders:\n  e2e: { repo: tests, use: tests, framework: playwright, run: sh run.sh$more }")
        execute(playwright(), create(mapOf("e2e" to "main")))
        assertEquals("CI=1", out.resolve("ci").readText().trim())
        temp.resolve("ci.env").writeText("CI=\n")
        execute(playwright(", env_file: ci.env"), create(mapOf("e2e" to "main")))
        assertEquals("CI=", out.resolve("ci").readText().trim())
    }

    @Test fun `a crash next to a known failure is not a success`() {
        e2e.tests(failed("A.y"), "kill -9 \$\$")
        val run = execute(config(rest = "known_failures: [{ test: A.y, cause: Bo }]"))
        assertEquals(RunStatus.ERROR to "The test command was ended from outside (code 137), so some tests may not have run.", run.status to run.reason)
    }

    @Test fun `a deployed application that broke is not flaky`() {
        val config = config(rest = "environments: { stage: { url: 'https://stage.example.com' } }")
        execute(config, create(environment = "stage"))
        // The same commits, but the address has another version now.
        val passed = store.list(dev.runner.store.RunFilter()).first()
        val label = FailureClassifier(store).label(passed.copy(id = passed.id + 1), config, listOf(dev.runner.tests.TestResult("A.x", TestStatus.FAILED, 1.0, "Boom")), sameApplication = false)
        assertEquals(FailureLabel.NEW, label.single().label)
        e2e.commit("run.sh" to "test -e $out/broken && cat bad.txt > r.xml || cat report.txt > r.xml", "bad.txt" to "<testsuite>${failed("A.x")}</testsuite>")
        val local = parse(configText(config = "results: r.xml", rest = "environments: { stage: { url: 'https://stage.example.com' } }"))
        assertEquals(RunStatus.PASSED, execute(local, create(environment = "stage")).status)
        out.resolve("broken").writeText("")
        assertEquals(RunStatus.FAILED, execute(local, create(environment = "stage")).status)
    }

    @Test fun `results from a build cache are not results of this run`() {
        e2e.commit("run.sh" to "mkdir -p results; cat report.txt > results/r.xml", "report.txt" to "<testsuite timestamp='2026-01-01T10:00:00.000Z'>${case("A.x")}</testsuite>")
        val run = execute(config())
        assertEquals(RunStatus.ERROR, run.status)
        assertContains(run.reason!!, "cache")
    }

    @Test fun `a screenshot goes to the test of its class`() {
        e2e.tests(failed("CartTest.opens") + failed("OrderHistoryTest.opens"), "mkdir shots; echo cart > shots/CartTest.opens.png; echo order > shots/OrderHistoryTest.opens.png")
        val run = execute(config(e2e = ", artifacts: shots"))
        assertEquals(listOf("CartTest.opens.png", "OrderHistoryTest.opens.png"), store.results(run.id).map { it.result.attachments.single().substringAfterLast('/') })
    }

    @Test fun `a secret in the start command is masked`() {
        val run = execute(config(e2e = ", secrets: [API_TOKEN]", rest = "environments:\n  local: { folder: web, start: echo tok-12345 }"), create(environment = "local"))
        assertContains(log(run, "application"), "$ echo ***")
    }

    // Incomplete runs, evidence and repeats

    @Test fun `stop keeps the results of tests that had finished`() = runBlocking {
        e2e.tests(case("A.x") + failed("A.y"), "touch $out/testing; sleep 60")
        val run = create()
        val job = launch(Dispatchers.IO) { executor().execute(run, config(), temp) { } }
        while (!out.resolve("testing").exists()) delay(20)
        job.cancelAndJoin()
        assertEquals(RunStatus.STOPPED, store.get(run.id)!!.status)
        assertEquals(listOf("A.x" to TestStatus.PASSED, "A.y" to TestStatus.FAILED), store.results(run.id).map { it.result.name to it.result.status })
    }

    @Test fun `fewer tests than last time are not a success`() {
        e2e.commit("short.txt" to "<testsuite>${case("A.x")}</testsuite>")
        e2e.tests(case("A.x") + case("A.y") + case("A.z"), "if test -e $out/short; then cat short.txt > results/r.xml; fi")
        execute(config())
        // The same test code: something else made it skip tests.
        out.resolve("short").writeText("")
        val run = execute(config())
        assertEquals(RunStatus.ERROR to "Only 1 of 3 tests ran.", run.status to run.reason)
        assertEquals(3, run.expectedTests)
        // New test code with a clean end is taken at its word, a failing command is not.
        e2e.tests(case("A.x"))
        assertEquals(RunStatus.PASSED, execute(config()).status)
        e2e.tests(case("A.x") + failed("A.y") + case("A.z")); execute(config())
        e2e.tests(failed("A.y"), "exit 1")
        val changed = execute(config())
        assertEquals("1 new failure. 1 tests ran, and 3 in run ${changed.id - 1} with other test code.", changed.reason)
        // Removed tests are not an error for good.
        assertEquals(RunStatus.PASSED to null, execute(config(rest = "known_failures: [{ test: A.y }]")).let { it.status to it.reason })
    }

    @Test fun `a check of stability runs the test many times`() {
        e2e.commit("run.sh" to "n=\$(cat $out/n 2>/dev/null || echo 0); n=\$((n+1)); echo \$n > $out/n; mkdir -p results; if [ \$n -eq 3 ]; then cat bad.txt > results/r.xml; exit 1; fi; cat good.txt > results/r.xml",
            "good.txt" to "<testsuite>${case("A.x")}</testsuite>", "bad.txt" to "<testsuite>${failed("A.x")}</testsuite>")
        val run = execute(config(run = "sh run.sh {filter}"), create(selection = Selection.Names(listOf("A.x"), times = 5)))
        assertEquals(RunStatus.FAILED to "Flaky: failed 1 of 5 times on the same commits.", run.status to run.reason)
        assertEquals(listOf("A.x", "A.x #2", "A.x #3", "A.x #4", "A.x #5"), store.results(run.id).map { it.result.name })
        assertEquals(FailureLabel.FLAKY, store.results(run.id)[2].label)
        assertEquals("Stable: passed 3 of 3 times.", execute(config(run = "sh run.sh {filter}"), create(selection = Selection.Names(listOf("A.x"), times = 3))).reason)
    }

    @Test fun `each round keeps its own screenshot and evidence, and Stop keeps the rounds`() = runBlocking {
        e2e.commit("run.sh" to "n=\$(cat $out/n 2>/dev/null || echo 0); n=\$((n+1)); echo \$n > $out/n; [ \$n -eq 4 ] && touch $out/testing && sleep 60; mkdir -p results shots; echo shot\$n > shots/A.x.png; cat bad.txt > results/r.xml; echo '{\"test\":\"A.x\",\"evidence\":{\"url\":\"http://x/'\$n'\"}}' > \"\$RUNNER_EVIDENCE_DIR/a.json\"; exit 1",
            "bad.txt" to "<testsuite>${failed("A.x")}</testsuite>")
        val config = config(run = "sh run.sh {filter}", e2e = ", artifacts: shots")
        val run = create(selection = Selection.Names(listOf("A.x"), times = 9))
        val job = launch(Dispatchers.IO) { executor().execute(run, config, temp) { events += it } }
        while (!out.resolve("testing").exists()) delay(20)
        job.cancelAndJoin()
        val results = store.results(run.id)
        assertEquals(listOf("A.x", "A.x #2", "A.x #3"), results.map { it.result.name })
        assertEquals(listOf("shot1", "shot2", "shot3"), results.map { home.resolve("runs/${run.id}/files/${it.result.attachments.single()}").readText().trim() })
        assertEquals(listOf("http://x/1", "http://x/2", "http://x/3"), results.map { store.evidence(run.id).getValue(it.result.name).url })
        assertContains(events, RunEvent.Progress(0, 3, 0, 9))
    }

    @Test fun `a check of stability stops when nothing can run`() {
        e2e.commit("run.sh" to "echo x >> $out/n; exit 1")
        val run = execute(config(run = "sh run.sh {filter}"), create(selection = Selection.Names(listOf("A.x"), times = 5)))
        assertEquals("The test command ended with code 1, but no test failed.", run.reason)
        assertEquals(1, out.resolve("n").readLines().size)
    }

    @Test fun `appium tests get a device and a server`() {
        program("adb", "case \"\$*\" in *avd*) echo Pixel_8; echo OK;; *devices*) echo 'List of devices attached'; echo 'emulator-5554 device product:x model:sdk';; esac")
        program("xcrun", "exit 1")
        program("emulator", "exit 1")
        program("appium", "[ \"\$1\" = server ] && exec python3 -c \"import http.server,sys; http.server.HTTPServer(('127.0.0.1', int(sys.argv[1])), type('H', (http.server.SimpleHTTPRequestHandler,), {'do_GET': lambda s: (s.send_response(200), s.end_headers())})).serve_forever()\" \"\$5\"")
        e2e.tests(case("A.x"), "echo \"\$RUNNER_TARGET \$RUNNER_PLATFORM \$RUNNER_DEVICE\" > $out/device; echo \"\$APPIUM_URL\" > $out/url")
        val mobile = parse(configText(config = "results: results/*.xml").replace("framework: selenium", "framework: appium"))
        assertEquals(RunStatus.PASSED, execute(mobile).status)
        assertEquals("emulator-5554 android Pixel 8", out.resolve("device").readText().trim())
        val url = out.resolve("url").readText().trim()
        assertFalse(runCatching { java.net.URI(url).toURL().openStream().close() }.isSuccess, "$url still answers")
        val missing = execute(mobile, store.create(RunRequest(1, mapOf("web" to "main", "e2e" to "main"), "e2e", target = "Galaxy")))
        assertEquals(RunStatus.ERROR to "The device \"Galaxy\" was not found on this computer.", missing.status to missing.reason)
    }

    @Test fun `chosen tests that did not run are missed`() {
        e2e.tests(case("A.x") + case("A.row(int)[1]") + case("A.row(int)[2]"))
        val names = Selection.Names(listOf("A.x", "A.row(int)[1]", "A.gone", "B.gone"))
        val run = execute(config(run = "sh run.sh {filter}"), create(selection = names))
        assertEquals(RunStatus.ERROR to "Only 3 of 5 tests ran.", run.status to run.reason)
    }

    @Test fun `tests that playwright gave no turn did not run`() {
        fun spec(name: String, inside: String = "") = "<testcase classname='a.spec.ts' name='$name' time='1'>$inside</testcase>"
        val report = "<testsuite>" + spec("known", "<failure message='Boom'>Boom</failure>") + spec("off", "<properties><property name='skip' value=''/></properties><skipped/>") + spec("later", "<skipped/>") + spec("last", "<skipped/>") + "</testsuite>"
        e2e.commit("report.txt" to report, "run.sh" to "echo 'Running 4 tests using 1 worker'; cat report.txt > \"\$PLAYWRIGHT_JUNIT_OUTPUT_FILE\"; echo '  2 did not run'; exit 1")
        val run = execute(parse("project: Demo\nrepos:\n  tests: { url: \"${e2e.url}\", branch: main }\nfolders:\n  e2e: { repo: tests, use: tests, framework: playwright, run: sh run.sh }\nflaky_tests: [{ test: 'a.spec.ts › known' }]"), create(mapOf("e2e" to "main")))
        assertEquals(RunStatus.ERROR to "Only 2 of 4 tests ran.", run.status to run.reason)
        assertEquals(listOf("a.spec.ts › known", "a.spec.ts › off"), store.results(run.id).map { it.result.name })
    }

    @Test fun `playwright says how many tests there are`() {
        e2e.commit("run.sh" to "echo 'Running 3 tests using 1 worker'; echo '  ✓  1 a.spec.ts:1:1 › Cart › opens (20ms)'; echo '  ✘  2 a.spec.ts:2:1 › Cart › adds (1.5s)'; exit 1")
        val run = execute(parse("project: Demo\nrepos:\n  tests: { url: \"${e2e.url}\", branch: main }\nfolders:\n  e2e: { repo: tests, use: tests, framework: playwright, run: sh run.sh }"), create(mapOf("e2e" to "main")))
        assertEquals("1 new failure. Only 2 of 3 tests ran.", run.reason)
        assertEquals(listOf("a.spec.ts › Cart › opens" to 0.02, "a.spec.ts › Cart › adds" to 1.5), store.results(run.id).map { it.result.name to it.result.seconds })
    }

    @Test fun `evidence is stored without secrets, and steps can come from the code`() {
        e2e.commit("src/ATest.kt" to "package demo\nclass ATest {\n  @Test fun pays() {\n    loginPage.login(\"admin\", \"hunter22\")\n    cart.open(1)\n  }\n}")
        e2e.tests("<testcase classname='demo.ATest' name='pays'><failure message='Boom'/></testcase>" + failed("A.y"),
            "echo '{\"test\":\"A.y\",\"evidence\":{\"browser\":\"Chrome 1\",\"steps\":[{\"text\":\"Enter tok-12345\"},{\"text\":\"Open https://a:pw@x.test/?token=abc\"}],\"failedRequests\":[{\"method\":\"GET\",\"url\":\"http://x/a?key=1\",\"status\":503}]}}' > \"\$RUNNER_EVIDENCE_DIR/a.json\"")
        val run = execute(config(e2e = ", secrets: [API_TOKEN]"))
        val evidence = store.evidence(run.id)
        assertEquals(listOf("Enter ***", "Open https://x.test/?token=***"), evidence.getValue("A.y").steps.map { it.text })
        assertEquals("http://x/a?key=***", evidence.getValue("A.y").failedRequests.single().url)
        assertEquals(dev.runner.evidence.FailureKind.NETWORK, store.results(run.id).single { it.result.name == "A.y" }.kind)
        assertFalse(home.resolve("runs/${run.id}/report/evidence").exists())
        val fromCode = evidence.entries.single { it.key.endsWith("pays") }.value
        assertEquals("code" to listOf("Login page: login", "Cart: open"), fromCode.source to fromCode.steps.map { it.text })
    }

    @Test fun `a repeat uses the commits of the first run`() {
        val first = execute(config())
        val old = e2e.git("rev-parse", "HEAD").trim()
        e2e.tests(failed("A.new"))
        val again = store.create(RunRequest(1, mapOf("web" to "main", "e2e" to "main"), "e2e", null, commits = first.refs.associate { it.folder to it.sha!! }))
        assertEquals(RunStatus.PASSED, execute(config(), again).status)
        assertEquals(old, store.get(again.id)!!.refs.single { it.folder == "e2e" }.sha)
    }

    @Test fun `a mark does not change a check of stability`() {
        e2e.commit("run.sh" to "mkdir -p results; if test -e $out/n; then cat bad.txt; else cat good.txt; fi > results/r.xml; touch $out/n", "good.txt" to "<testsuite>${case("A.x")}</testsuite>", "bad.txt" to "<testsuite>${failed("A.x")}</testsuite>")
        val run = execute(config(run = "sh run.sh {filter}"), create(selection = Selection.Names(listOf("A.x"), times = 3)))
        val before = store.results(run.id).map { it.label }
        relabel(store, run, config(rest = "known_failures: [{ test: A.x }]"))
        assertEquals(before, store.results(run.id).map { it.label })
    }

    @Test fun `marks change the labels and the status of a finished run`() {
        e2e.tests(failed("A.y") + case("A.x"), "exit 1")
        val run = execute(config())
        val marked = relabel(store, run, config(rest = "flaky_tests: [{ test: A.y }]"))
        assertEquals(RunStatus.PASSED to null, marked.status to marked.reason)
        assertEquals(listOf(FailureLabel.FLAKY, null), store.results(run.id).map { it.label })
        assertEquals(RunStatus.FAILED, relabel(store, marked, config()).status)
    }

    @Test fun `a bug report says what is known`() {
        e2e.tests(failed("CartTest.adds_item").replace("Boom", "org.x.AssertionFailedError: expected: &lt;8&gt; but was: &lt;6&gt;"),
            "echo '{\"test\":\"CartTest.adds_item\",\"evidence\":{\"browser\":\"Chrome 1\",\"url\":\"http://x/cart\",\"steps\":[{\"text\":\"Open /\"},{\"text\":\"Check\",\"failed\":true},{\"text\":\"later\"}]}}' > \"\$RUNNER_EVIDENCE_DIR/a.json\"")
        val run = execute(config())
        val report = BugReport.of(store, run, config(), "CartTest.adds_item")
        val failure = report.failures.single()
        assertEquals(listOf("Open /", "Check"), failure.steps)
        assertEquals("8" to "6", failure.expected to failure.actual)
        assertEquals(listOf(Fact("Browser", "Chrome 1"), Fact("Page", "http://x/cart")), failure.facts)
        assertEquals(listOf("Run", "Commit of e2e", "Commit of web"), report.facts.map { it.name })
        assertEquals(1, BugReport.of(store, run, null, null).failures.size)
    }

    @Test fun `the rounds of one test are one bug`() {
        e2e.tests(failed("CartTest.pays"), "exit 1")
        val run = execute(config(run = "sh run.sh {filter}"), create(selection = Selection.Names(listOf("CartTest.pays"), times = 3)))
        val failure = BugReport.of(store, run, config(), null).failures.single()
        assertEquals("CartTest.pays" to "The test passes: pays", failure.test to failure.expected)
        assertEquals("Failed 3 of 3 times on the same commits", failure.facts.single { it.name == "Stability check" }.value)
        assertEquals(emptyList(), failure.alsoIn)
    }

    @Test fun `tests that fail on the same request are one bug, other failures are not`() {
        fun evidence(test: String, id: Int) = "echo '{\"test\":\"$test\",\"evidence\":{\"failedRequests\":[{\"method\":\"POST\",\"url\":\"http://x/api/carts/$id?t=$id\",\"status\":500}]}}' > \"\$RUNNER_EVIDENCE_DIR/$id.json\""
        e2e.tests(failed("CartTest.adds") + failed("CartTest.pays") + failed("LoginTest.opens") + failed("LoginTest.closes"), evidence("CartTest.adds", 1) + "; " + evidence("CartTest.pays", 2))
        val failures = BugReport.of(store, execute(config()), config(), null).failures
        assertEquals(listOf("CartTest.adds", "LoginTest.opens", "LoginTest.closes"), failures.map { it.test })
        assertEquals(listOf("CartTest.pays"), failures.first().alsoIn)
    }

    @Test fun `variables come from the file, the computer and Runner`() {
        e2e.tests(case("A.x"), "env > $out/env")
        temp.resolve("e2e.env").writeText("BASE=http://own\n")
        val run = execute(config(e2e = ", env_file: e2e.env, env: { API: '${'$'}{BASE}/api', BASE: http://file, TOKEN_COPY: '${'$'}{API_TOKEN}', LANGUAGE: '${'$'}{SHARED}-PL', WHERE: '${'$'}{RUNNER_DIR_WEB}/x', PATH: '/extra:${'$'}{PATH}' }", rest = "env: { SHARED: pl, ONLY: project }"))
        assertEquals(RunStatus.PASSED, run.status, run.reason)
        val env = out.resolve("env").readLines().associate { it.substringBefore('=') to it.substringAfter('=') }
        assertEquals(listOf("http://own/api", "http://own", "tok-12345", "pl-PL", "project"), listOf("API", "BASE", "TOKEN_COPY", "LANGUAGE", "ONLY").map(env::get))
        assertTrue(env.getValue("WHERE").endsWith("/x") && ":/extra:" in env.getValue("PATH"))
        assertEquals("X in env uses NOPE, which has no value.", execute(config(e2e = ", env: { X: '${'$'}{NOPE}' }")).reason)
    }

    @Test fun `before and after stand around the tests, also when they fail or take too long`() {
        e2e.tests(failed("A.x"), "echo tests >> $out/order; exit 1")
        val around = ", before: 'echo before >> $out/order', after: 'echo after >> $out/order; exit 3'"
        val run = execute(config(e2e = around))
        assertEquals(listOf("before", "tests", "after"), out.resolve("order").readLines())
        assertEquals("1 new failure.", run.reason); assertContains(log(run, "tests"), "The after command ended with code 3.")

        e2e.tests(case("A.x"), "sleep 30")
        val slow = execute(config(e2e = "$around, timeout: 2s"))
        assertEquals(RunStatus.ERROR to "The tests did not finish within 2s, so Runner ended them.", slow.status to slow.reason)
        assertEquals(listOf("A.x"), store.results(slow.id).map { it.result.name })
        assertEquals("after", out.resolve("order").readLines().last())
    }

    @Test fun `services start first and stop last`() {
        e2e.tests(case("A.x"), "echo tests >> $out/order")
        val run = execute(config(rest = """
environments:
  local:
    folder: web
    env: { NAME: shop }
    start: echo "app ${'$'}NAME" >> $out/order
    stop: echo stop app >> $out/order
    services:
      db: { start: "echo ready; echo db ${'$'}NAME >> $out/order; sleep 60", ready_text: ready, stop: echo stop db >> $out/order }
"""), create(environment = "local"))
        assertEquals(RunStatus.PASSED, run.status, run.reason)
        assertEquals(listOf("db shop", "app shop", "tests", "stop app", "stop db"), out.resolve("order").readLines())
        assertContains(log(run, "application"), "[db] ready")
    }

    @Test fun `a web server that does not start is explained`() {
        e2e.tests(null, "echo 'Error: Timed out waiting 60000ms from config.webServer.'; exit 1")
        assertEquals("The web server that the tests start did not answer: Timed out waiting 60000ms from config.webServer. If the application needs a build first, add it to the install command.", execute(config()).reason)
    }

    private fun playwright(e2e: String = "", run: String = "sh run.sh") = parse(configText(config = "results: results/*.xml", run = run, e2e = e2e).replace("selenium", "playwright"))

    @Test fun `a stopped run says why its tests failed`() {
        e2e.commit("run.sh" to """
            printf '%s\n' '{"id":"1","project":"phone","name":"a.spec.ts › pays","status":"FAILED","seconds":2.5,"error":"Error: Boom\n\n    at a.spec.ts:3:1","attachments":[]}' '{"id":"2","project":"phone","name":"a.spec.ts › opens","status":"PASSED","seconds":1}' '{"id":"3","na' >> "${'$'}RUNNER_RESULTS_FILE"
            touch $out/ready; sleep 60
        """.trimIndent())
        val run = create()
        val result = runBlocking {
            val job = launch(Dispatchers.IO) { executor().execute(run, playwright(), temp) { events += it } }
            while (!out.resolve("ready").exists()) delay(20)
            job.cancelAndJoin(); store.get(run.id)!!
        }
        assertEquals(RunStatus.STOPPED, result.status)
        val results = store.results(run.id).map { it.result }
        assertEquals(listOf("a.spec.ts › pays" to "Error: Boom", "a.spec.ts › opens" to null), results.map { it.name to it.cause })
        assertContains(results.first().details!!, "a.spec.ts:3:1")
        assertFalse(home.resolve("runs/${run.id}/report/results.jsonl").exists())
    }

    private fun limited(max: Int) = store.create(RunRequest(1, mapOf("web" to "main", "e2e" to "main"), "e2e", maxFailures = max))

    @Test fun `the tests end after the chosen number of failures`() {
        e2e.commit("run.sh" to "mkdir -p results; cat one.txt > results/1.xml; cat two.txt > results/2.xml; sleep 60; touch $out/late",
            "one.txt" to "<testsuite>${failed("A.x")}</testsuite>", "two.txt" to "<testsuite>${failed("B.x")}${case("B.y")}</testsuite>")
        val run = execute(config(), limited(2))
        assertEquals(RunStatus.FAILED to "2 new failures. Stopped after 2 failures.", run.status to run.reason)
        assertFalse(out.resolve("late").exists())
        assertEquals(null, store.lastComplete(create()))
        // Marks do not make such a run green.
        assertEquals(RunStatus.ERROR to "Stopped after 2 failures.", relabel(store, run, config(rest = "flaky_tests: [{ test: A.x }, { test: B.x }]")).let { it.status to it.reason })
    }

    @Test fun `the reason has the line that says what went wrong`() {
        assertEquals("The install command of e2e ended with code 2. e: Main.kt:3 Unresolved reference", execute(config(e2e = ", install: 'echo building; echo \"e: Main.kt:3 Unresolved reference\"; exit 2'")).reason)
        e2e.tests(null, "echo 'SyntaxError: Unexpected token'; exit 1")
        assertEquals("The test command ended with code 1, but no test failed. SyntaxError: Unexpected token", execute(config()).reason)
    }
}
