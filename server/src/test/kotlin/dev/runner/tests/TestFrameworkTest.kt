package dev.runner.tests

import dev.runner.config.FolderConfig
import dev.runner.config.FolderUse
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class TestFrameworkTest {
    private val reports = Path.of("/reports")
    private fun names(vararg names: String) = Selection.Names(names.toList())
    private fun build(framework: String, run: String, selection: Selection, results: String? = null) =
        frameworkOf(framework).command(FolderConfig("e2e", use = FolderUse.TESTS, framework = framework, run = run, results = results), selection, reports)

    private fun gradle(selection: Selection, run: String = "./gradlew test --tests {filter}") = build("selenium", run, selection).command
    private fun maven(selection: Selection) = build("selenium", "mvn test -Dtest={filter} -q", selection).command
    private fun playwright(selection: Selection, run: String = "npx playwright test") = build("playwright", run, selection).command

    @Test fun `selenium runs everything without the filter`() {
        assertEquals("./gradlew test", gradle(Selection.All))
        assertEquals("mvn test -q", maven(Selection.All))
        assertEquals("./gradlew test --info", gradle(Selection.All, "./gradlew test --tests \"{filter}\" --info"))
    }

    @Test fun `selenium repeats the option for each name`() {
        assertEquals("./gradlew test --tests 'A.x' --tests 'B.y'", gradle(names("A.x", "B.y")))
        assertEquals("./run 'A.x' 'B.y'", gradle(names("A.x", "B.y"), "./run {filter}"))
    }

    @Test fun `names are quoted for the shell`() = assertEquals("./gradlew test --tests 'A.it'\\''s'", gradle(names("A.it's")))

    @Test fun `special characters in names stay as they are`() = assertEquals("./gradlew test --tests 'A.costs $5 \\1'", gradle(names("A.costs $5 \\1")))

    @Test fun `maven gets one list with methods after a hash`() =
        assertEquals("mvn test -Dtest='demo.A#x,demo.B#y' -q", maven(names("demo.A.x", "demo.B.y")))

    @Test fun `parameters are not part of a gradle filter`() =
        assertEquals("./gradlew test --tests 'A.adds*' --tests 'A.sums*' --tests 'B.*'", gradle(names("A.adds(int)[1]", "A.sums(String, int)[2]", "B.[1] five")))

    @Test fun `chosen tests need a filter in the command`() {
        assertFailsWith<ReportException> { gradle(names("A.x"), "./gradlew test") }
    }

    @Test fun `selenium results come from the folder`() {
        assertEquals("build/test-results/**/*.xml", build("selenium", "x", Selection.All).resultsGlob)
        assertEquals("out/*.xml", build("selenium", "x", Selection.All, "out/*.xml").resultsGlob)
    }

    @Test fun `playwright adds its report`() {
        val command = build("playwright", "npx playwright test", Selection.All)
        assertEquals("npx playwright test --reporter=list,junit,'/reports/runner-reporter.cjs'", command.command)
        assertEquals(mapOf("PLAYWRIGHT_JUNIT_OUTPUT_FILE" to "/reports/junit.xml", "RUNNER_RESULTS_FILE" to "/reports/results.jsonl"), command.env)
        assertEquals("/reports/junit.xml", command.resultsGlob)
    }

    @Test fun `npm scripts need two dashes`() {
        assertEquals("npm test -- --reporter=list,junit,'/reports/runner-reporter.cjs'", playwright(Selection.All, "npm test"))
        assertEquals("npm run e2e -- --project=phone --reporter=list,junit,'/reports/runner-reporter.cjs'", playwright(Selection.All, "npm run e2e -- --project=phone"))
        assertEquals("pnpm test --reporter=list,junit,'/reports/runner-reporter.cjs'", playwright(Selection.All, "pnpm test"))
    }

    @Test fun `playwright filters by title`() {
        assertEquals("npx playwright test --reporter=list,junit,'/reports/runner-reporter.cjs' --grep '(^| )(a\\.spec\\.ts Cart adds \\(1\\))(?= @|$)'", playwright(names("a.spec.ts › Cart › adds (1)")))
        assertEquals("npx playwright test --reporter=list,junit,'/reports/runner-reporter.cjs' --grep '(^| )(phone a\\.spec\\.ts Cart opens|b\\.spec\\.ts total)(?= @|$)'", playwright(names("[phone] › a.spec.ts › Cart › opens", "b.spec.ts › total")))
    }

    @Test fun `quotes around the filter do not reach the build tool`() {
        assertEquals("mvn test -Dtest='A\$Inner#x'", gradle(names("A\$Inner.x"), "mvn test -Dtest=\"{filter}\""))
        assertEquals("mvn test -Dtest='A#x'", gradle(names("A.x"), "mvn test \"-Dtest={filter}\""))
        assertEquals("mvn test", gradle(Selection.All, "mvn test \"-Dtest={filter}\""))
    }
}
