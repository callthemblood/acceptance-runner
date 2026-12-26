package dev.runner.coverage

import dev.runner.config.CoverageConfig
import dev.runner.config.FolderConfig
import dev.runner.config.FolderUse
import dev.runner.process.ProcessRunner
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createParentDirectories
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class TagsAndRulesTest {
    @TempDir lateinit var temp: Path
    private val app get() = temp.resolve("app").createDirectories()
    private val tests get() = temp.resolve("tests").createDirectories()
    private fun Path.file(path: String, text: String = "") = resolve(path).createParentDirectories().writeText(text.trimIndent())

    private fun wrapped() {
        tests.file("playwright.config.ts", "export default defineConfig({ testDir: './scenarios' })")
        tests.file("support/scenario.ts", """
            import { test } from '@playwright/test';
            const base = test.extend<{ user: string }>({ user: async ({}, use) => use('x') });
            export const scenario = base.extend<Steps>({ a: 1 });
            export const feature = test.describe;
            export const scenarioCount = scenario.length;
        """)
        tests.file("scenarios/cart.spec.ts", """
            import { feature, scenario } from '../support/scenario.ts';
            feature('Cart', { tag: ['@check_out', '@home'] }, () => {
              scenario.beforeEach(async ({ given }) => { await given.open('/ignored'); });
              scenario('CRT-1, CRT-2: adds an item @smoke', async () => {});
              scenario('CRT-3: pays', { tag: '@pay-ments' }, async () => {});
              for (const f of formats) {
                scenario(`CRT-4: saves "${'$'}{f}"`, { tag: '@export' }, async () => {});
              }
            });
        """)
        for (page in listOf("check_out", "home", "payments", "pay_ments", "export", "old_page")) app.file("lib/features/$page/a.dart")
    }
    private fun scan(how: CoverageConfig = CoverageConfig(), listed: List<ListedTest>? = null, rules: List<CoveredRule> = emptyList()) =
        CoverageScanner.scan(listOf(CoverageScanner.App("app", app, null, "data-testid")), CoverageScanner.Tests(tests, null, listed), "now", emptyMap(), how, rules)
    private fun Coverage.links() = pages.associate { it.path to it.tests.map { test -> test.name.substringAfterLast(" › ").substringBefore(':') } }

    @Test fun `wrappers of test and describe are tests and groups`() {
        wrapped()
        val cases = TestSources.find(tests)
        assertEquals(listOf("cart.spec.ts › Cart › CRT-1, CRT-2: adds an item @smoke", "cart.spec.ts › Cart › CRT-3: pays"), cases.map { it.name })
        assertEquals(setOf("@check_out", "@home", "@smoke"), cases.first().tags)
        assertContains(cases.first().before, "/ignored")
    }

    @Test fun `tags tie tests to pages`() {
        wrapped()
        val coverage = scan()
        assertEquals(mapOf("check_out" to listOf("CRT-1, CRT-2", "CRT-3"), "export" to emptyList(), "home" to listOf("CRT-1, CRT-2", "CRT-3"), "pay_ments" to listOf("CRT-3"), "payments" to emptyList(), "old_page" to emptyList()), coverage.links())
        assertEquals("@old_page" to "tag @home", coverage.pages.single { it.path == "old_page" }.tag to coverage.pages.single { it.path == "home" }.tests.first().via)
        assertEquals(listOf("@smoke"), coverage.otherTags)
        assertEquals(listOf("1 test has a title that is put together while the tests load, so the code does not say it. Set coverage.tests to list for a Playwright folder."), coverage.problems)
        assertEquals("code", coverage.source)
    }

    @Test fun `the list of the framework has the real titles`() {
        wrapped()
        val listed = TestList.parse("""
            Loading…
            {
              "config": { "rootDir": "/x" },
              "suites": [ { "title": "cart.spec.ts", "file": "cart.spec.ts", "specs": [], "suites": [ { "title": "Cart", "specs": [
                { "title": "CRT-4: saves \"CSV\"", "tags": ["check_out", "export"], "file": "cart.spec.ts", "line": 7, "tests": [] },
                { "title": "CRT-4: saves \"CSV\"", "tags": ["check_out", "export"], "file": "cart.spec.ts", "line": 7, "tests": [] }
              ] } ] } ],
              "errors": []
            }
        """.trimIndent())
        assertEquals(listOf(ListedTest("cart.spec.ts › Cart › CRT-4: saves \"CSV\"", setOf("@check_out", "@export"), "cart.spec.ts", 7)), listed)
        val coverage = scan(CoverageConfig(exclude = listOf("old*", "home")), listed)
        assertEquals(mapOf("check_out" to listOf("CRT-4"), "export" to listOf("CRT-4"), "pay_ments" to emptyList(), "payments" to emptyList()), coverage.links())
        assertEquals("list" to emptyList<String>(), coverage.source to coverage.problems)
        assertEquals("Boom", assertFailsWith<ListException> { TestList.parse("{\n\"suites\": [], \"errors\": [{ \"message\": \"Boom\\nat x\" }] }") }.message)
    }

    @Test fun `another pattern of the tag, also for addresses`() {
        app.file("package.json", "{}")
        app.file("src/App.tsx", "const r = createBrowserRouter([{ path: '/', element: <Start/> }, { path: '/admin/users/:id', element: <User/> }])")
        tests.file("a.spec.ts", "test('one', { tag: '@page:users' }, async () => {}); test('two @page:home', async () => {});")
        assertEquals(mapOf("/" to listOf("two @page"), "/admin/users/:id" to listOf("one")), scan(CoverageConfig(tag = "@page:{page}")).links())
    }

    @Test fun `tags of junit and testng`() {
        tests.file("src/T.kt", """
            package demo
            @Tag("cart")
            class T {
              @Test @Tag("orders") fun pays() { open() }
              @Test(groups = ["smoke", "home"]) fun opens() { open() }
            }
        """)
        assertEquals(listOf(setOf("@orders", "@cart"), setOf("@smoke", "@home", "@cart")), TestSources.find(tests).map { it.tags })
    }

    @Test fun `rules come from the documents`() {
        wrapped()
        temp.file("doc/logic/cart.md", """
            # Cart
            See CRT-9 and [CRT-1](x).
            | ID | Rule | State |
            | --- | --- | --- |
            | CRT-1 | The **cart** keeps [items](x). | Decided |
            | CRT-5 | Never tested, unlike CRT-1. | |
            - **CRT-2**: adds up
            ### CRT-3 Paying
            | 25 Dec | Changed CRT-7 (CRT-7) | |
            - The bar has four items. (CRT-6, decided with `x`)
            - Mentions a rule (CRT-5).
        """)
        temp.file("doc/other.md", "| CRT-1 | Again |")
        val rules = Rules.read(temp, listOf("doc/**/*.md"), Regex(CoverageConfig().ruleId))
        assertEquals(listOf("CRT-1" to "The cart keeps items.", "CRT-5" to "Never tested, unlike CRT-1.", "CRT-2" to "adds up", "CRT-3" to "Paying", "CRT-6" to "The bar has four items."), rules.map { it.id to it.text })
        val coverage = scan(CoverageConfig(rules = listOf("doc/**/*.md")), listOf(ListedTest("CRT-1, CRT-8: x", emptySet(), "a", 1), ListedTest("CRT-11: y", emptySet(), "a", 2)), rules)
        assertEquals(mapOf("CRT-1" to 1, "CRT-5" to 0, "CRT-2" to 0, "CRT-3" to 0, "CRT-6" to 0), coverage.rules.associate { it.id to it.tests.size })
        assertEquals(listOf("CRT-11", "CRT-8"), coverage.unknownRules.keys.toList())
    }

    @Test fun `a folder that cannot be listed says why`() {
        val folder = FolderConfig("r", "/", FolderUse.TESTS, framework = "playwright", run = "npx playwright test")
        fun reason(f: FolderConfig = folder) = runBlocking { assertFailsWith<ListException> { TestList(ProcessRunner()).of(f, tests, temp, emptyMap()) }.message!! }
        assertEquals("there is no package.json", reason())
        assertEquals("only Playwright can list its tests", reason(folder.copy(framework = "selenium")))
        tests.resolve("node_modules").createDirectories()
        assertTrue(reason().isNotBlank())
    }
}
