package dev.runner.run

import dev.runner.config.ConfigParser
import dev.runner.config.ParseResult
import dev.runner.config.ProjectConfig
import dev.runner.env.EnvironmentManager
import dev.runner.env.HttpProbe
import dev.runner.git.GitClient
import dev.runner.git.TestRepository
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

    private fun config(web: String = "", e2e: String = "", rest: String = "", run: String = "sh run.sh"): ProjectConfig = parse("""
project: Demo
repos:
  web: { url: "${this.web.url}", branch: main }
  tests: { url: "${this.e2e.url}", branch: main }
folders:
  web: { repo: web, use: app$web }
  e2e: { repo: tests, use: tests, framework: selenium, run: "$run", results: results/*.xml$e2e }
$rest""")
    private fun parse(text: String) = assertIs<ParseResult.Ok>(ConfigParser.parse(text), "${ConfigParser.parse(text)}").config

    private fun executor() = ProcessRunner().let { RunExecutor(home, GitClient(home, it), EnvironmentManager(it, HttpProbe()), it, store, mapOf("API_TOKEN" to "tok-12345")) }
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
}
