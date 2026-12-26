package dev.runner.api

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class RoutesTest : ApiTest() {
    private fun json(text: String) = JsonPrimitive(text).toString()

    @Test fun `adds a project by its file`() = api {
        assertEquals(emptyList(), get("/projects").list)
        val added = addProject()
        assertEquals("Demo", added.string("name")); assertEquals(file.toString(), added.string("configPath"))
        assertEquals(added.json, addProject().json)
        assertEquals(listOf(added.json), get("/projects").json.jsonArray.toList())
    }

    @Test fun `creates the file when there is none, also from a folder`() = api {
        temp.resolve("shop: new").toFile().mkdir()
        assertEquals("shop: new", post("/projects", """{ "configPath": "$temp/shop: new" }""").string("name"))
        val config = get("/projects/1/config")
        assertEquals(emptyList(), config["errors"].jsonArray.toList())
        assertEquals(config.string("text"), temp.resolve("shop: new/runner.yaml").readText())
    }

    @Test fun `a wrong path is explained`() = api {
        for (path in listOf("relative/runner.yaml", "$temp/none/runner.yaml", "")) {
            val answer = post("/projects", """{ "configPath": "$path" }""")
            assertEquals(400, answer.status, path); assertEquals("invalid_request", answer.string("error"))
        }
        assertEquals(400, post("/projects", "{ not json").status)
    }

    @Test fun `saves the configuration`() = api {
        addProject()
        val opened = get("/projects/1/config")
        val text = opened.string("text").replace("Demo", "Shop")
        val saved = put("/projects/1/config", """{ "text": ${json(text)}, "baseHash": "${opened.string("hash")}" }""")
        assertEquals(200, saved.status); assertEquals(text, file.readText()); assertEquals(saved.string("hash"), get("/projects/1/config").string("hash"))
        assertEquals("Shop", get("/projects").list.single().getValue("name").jsonPrimitive.content)
    }

    @Test fun `saving over a changed file is refused`() = api {
        addProject()
        val opened = get("/projects/1/config")
        file.writeText(file.readText() + "# by hand\n")
        val answer = put("/projects/1/config", """{ "text": "project: X", "baseHash": "${opened.string("hash")}" }""")
        assertEquals(409, answer.status); assertEquals("config_changed", answer.string("error"))
        assertEquals(file.readText(), answer.string("text")); assertContains(file.readText(), "# by hand")
        assertEquals(get("/projects/1/config").string("hash"), answer.string("hash"))
    }

    @Test fun `a wrong configuration is not saved`() = api {
        addProject()
        val opened = get("/projects/1/config")
        val answer = put("/projects/1/config", """{ "text": ${json(opened.string("text") + "oops: 1\n")}, "baseHash": "${opened.string("hash")}" }""")
        assertEquals(422, answer.status); assertEquals("invalid_config", answer.string("error"))
        assertEquals("""{"line":6,"field":"oops","message":"Unknown field \"oops\"."}""", answer["errors"].jsonArray.single().toString())
        assertEquals(opened.string("text"), file.readText())
    }

    @Test fun `a file with errors can still be opened`() = api {
        addProject(); file.writeText("project: [")
        assertEquals(1, get("/projects/1/config")["errors"].jsonArray.size)
        assertEquals(422, startRun().status)
        file.toFile().delete()
        assertEquals(404, get("/projects/1/config").status)
    }

    @Test fun `lists branches and suggests folders`() = api {
        addProject()
        assertEquals(listOf("main"), get("/projects/1/repos/mono/branches").list.map { it.getValue("name").jsonPrimitive.content })
        assertEquals("""[{"path":"web","kind":"Angular","reason":"Has angular.json","use":"APP","config":{}}]""", post("/projects/1/repos/mono/scan", """{ "branch": "main" }""").text)
        repo.commit("pw/playwright.config.ts" to "webServer")
        val found = post("/projects/1/repos/mono/scan", """{ "branch": "main" }""").list
        assertEquals("""{"framework":"playwright","install":"npm install","run":"npx playwright test"}""", found.first().getValue("config").toString())
        assertEquals("""{"start":"by-tests"}""", found.last().getValue("config").toString())
        assertEquals(404, get("/projects/1/repos/none/branches").status)
        val missing = post("/projects/1/repos/mono/scan", """{ "branch": "none" }""")
        assertEquals(502, missing.status); assertEquals("git", missing.string("error"))
        assertEquals(emptyList(), home.resolve("work").toFile().list().orEmpty().toList())
    }

    @Test fun `commands must be approved first`() = api {
        addProject()
        val refused = startRun()
        assertEquals(409, refused.status); assertEquals("commands_not_approved", refused.string("error"))
        assertEquals("""["sh run.sh"]""", refused["commands"].toString())
        assertEquals(409, post("/projects/1/commands/approve", """{ "hash": "old" }""").status)
        assertEquals(204, approve().status)
        assertEquals(201, startRun().status)
    }

    @Test fun `a shared environment needs a confirmation`() = api {
        file.writeText(file.readText() + "environments:\n  staging: { url: \"https://staging.example.com\", confirm: true }\n")
        addProject()
        val answer = post("/runs", """{ "projectId": 1, "refs": {}, "testsFolder": "e2e", "environment": "staging", "selection": { "type": "all" } }""")
        assertEquals(409, answer.status); assertEquals("confirmation_required", answer.string("error"))
    }

    @Test fun `a run with its results, log and files`() = api {
        val id = finishedRun()
        val run = get("/runs/$id")
        assertEquals("FAILED", run.string("status")); assertEquals("""{"passed":1,"new":1,"known":0,"flaky":0,"skipped":0}""", run["counts"].toString())
        assertEquals(setOf("id", "projectId", "status", "reason", "testsFolder", "environment", "refs", "stages", "counts", "createdAt", "finishedAt", "chosenTests", "expectedTests", "origin", "averageSeconds", "target", "times", "maxFailures"), run.obj.keys)
        assertEquals(JsonNull, run["environment"])
        assertEquals(listOf(run.json), get("/runs?project=1&tests=e2e&branch=main&days=7").json.jsonArray.toList())
        assertEquals(emptyList(), get("/runs?branch=other").list)

        val failed = get("/runs/$id/results").list.last()
        assertEquals("NEW", failed.getValue("label").jsonPrimitive.content); assertEquals("Boom", failed.getValue("cause").jsonPrimitive.content)
        val log = get("/runs/$id/log?source=tests")
        assertEquals(0, log["from"].jsonPrimitive.int); assertEquals("""["$ sh run.sh","running"]""", log["lines"].toString())
        assertEquals(400, get("/runs/$id/log?source=../x").status)

        val shot = call("GET", "/api/runs/$id/files/" + failed.getValue("attachments").jsonArray.single().jsonPrimitive.content)
        assertEquals("shot\n", shot.text); assertEquals("image/png", shot.response.headers["Content-Type"])
    }

    @Test fun `only files of the run are served, and pages among them are not opened`() = api {
        val id = finishedRun()
        home.resolve("runs/$id/files/page.html").writeText("<script>1</script>")
        for (path in listOf("../tests.log", "../../../runner.db", "%2e%2e/tests.log", "..%2f..%2f..%2frunner.db", "none.png", "")) assertEquals(404, get("/runs/$id/files/$path").status, path)
        assertContains(get("/runs/$id/files/page.html").response.headers["Content-Disposition"]!!, "attachment")
    }

    @Test fun `events of a finished run end at once`() = api {
        val answer = get("/runs/${finishedRun()}/events")
        assertContains(answer.response.headers["Content-Type"]!!, "text/event-stream")
        assertContains(answer.text, "event: finished\ndata: {\"status\":\"FAILED\",\"reason\":\"1 new failure.\"}\n\n")
        assertEquals(404, get("/runs/99/events").status)
    }

    @Test fun `events of an active run arrive in order`() = api {
        addProject(); approve()
        val text = get("/runs/${startRun()["id"].jsonPrimitive.int}/events").text
        val data = Regex("event: (\\w+)\ndata: (.*)\n").findAll(text).map { it.groupValues[1] to it.groupValues[2] }.toList()
        assertEquals("finished", data.last().first)
        assertContains(data, "log" to """{"source":"tests","n":1,"line":"running"}""")
        assertContains(data, "progress" to """{"passed":1,"failed":1,"skipped":0,"total":null}""")
        assertContains(data.filter { it.first == "stage" }.map { it.second }, """{"stage":"BUILD","status":"SKIPPED","seconds":null}""")
    }

    @Test fun `compares runs and stops them`() = api {
        val a = finishedRun()
        repo.commit("e2e/report.txt" to "<testsuite><testcase classname='A' name='x'/><testcase classname='A' name='y'/></testsuite>")
        val b = finishedRun()
        assertEquals("""[{"name":"A.y","before":"FAILED","after":"PASSED"}]""", get("/runs/compare?a=$a&b=$b").text)
        assertEquals("[]", get("/projects/1/flaky").text)
        assertEquals(204, post("/runs/$b/stop").status)
        assertEquals(404, post("/runs/99/stop").status)
    }

    @Test fun `unknown things are not found`() = api {
        for (path in listOf("/projects/9/config", "/projects/x/config", "/runs/9", "/runs/9/results", "/runs/9/log?source=tests", "/projects/9/flaky", "/nothing")) {
            val answer = get(path)
            assertEquals(404, answer.status, path); assertEquals("not_found", answer.string("error"), path)
        }
    }

    @Test fun `the interface is served for its own addresses`() = api {
        for (path in listOf("/", "/history", "/runs/7")) {
            val page = call("GET", path)
            assertEquals(200, page.status, path); assertContains(page.text, "<div id=\"root\">")
        }
        assertFalse(home.resolve("work/1").exists())
    }

    @Test fun `numbers, history, repeats and marks`() = api {
        val id = finishedRun()
        assertEquals("0.5", get("/runs/$id/stats")["stats"].jsonObject.getValue("passRate").toString())
        val tests = get("/projects/1/tests")
        assertEquals("""[{"id":$id,"status":"FAILED"""", tests["runs"].toString().substringBefore(",\"createdAt"))
        assertEquals(listOf("A.x", "A.y"), tests["tests"].jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content })
        val repeat = post("/runs/$id/repeat", """{ "failed": true }""")
        assertEquals(201, repeat.status); assertEquals("1", repeat.string("chosenTests"))
        val report = get("/runs/$id/bug-report?test=A.y")
        assertEquals("Boom", report["failures"].jsonArray.single().jsonObject.getValue("cause").jsonPrimitive.content)
        assertEquals(404, get("/runs/$id/bug-report?test=A.x").status)
        app.runs.forgetAttachments(id.toLong())
        assertEquals(404, get("/runs/$id/bug-report.zip?test=A.y").status)
        val shot = "0/shot.png"
        home.resolve("runs/$id/files/$shot").let { Files.createDirectories(it.parent); Files.write(it, byteArrayOf(1, 2, 3)) }
        app.runs.saveResults(id.toLong(), app.runs.results(id.toLong()).map { if (it.result.name == "A.y") it.copy(result = it.result.copy(attachments = listOf(shot, "0/../../run.log"))) else it })
        val zip = call("GET", "/api/runs/$id/bug-report.zip?test=A.y")
        assertEquals(200, zip.status); assertContains(zip.text, "shot.png"); assertFalse("run.log" in zip.text)
        file.writeText(file.readText() + "known_failures: [{ test: A.y }]\n")
        assertEquals("PASSED", post("/runs/$id/relabel").string("status"))
        assertEquals(404, post("/runs/$id/trace", """{ "path": "../tests.log" }""").status)
    }

    @Test fun `saved runs and coverage`() = api {
        file.writeText(file.readText().replace("folders:\n", "folders:\n  web: { repo: mono, path: web, use: app }\n") + "presets: [{ name: Quick, tests: e2e }]\ncoverage_links: [{ test: demo.T.x, page: /a }]\n")
        repo.commit("web/src/r.ts" to "const r: Routes = [{ path: 'a', component: AComponent }];", "e2e/T.kt" to "package demo\nclass T { @Test fun x() { ping() }\n @Test fun y() { ping() } }")
        addProject(); approve()
        assertEquals("""[{"name":"Quick","tests":"e2e","environment":null,"branches":{},"target":null,"schedule":null,"days":["mon","tue","wed","thu","fri","sat","sun"],"next":null}]""", get("/projects/1/presets").text)
        assertEquals("Quick", post("/projects/1/presets/start", """{ "name": "Quick" }""").string("origin"))
        assertEquals("null", get("/projects/1/coverage")["coverage"].toString())
        val scanned = post("/projects/1/coverage/scan")
        assertEquals("""["demo.T.y"]""", scanned["unlinked"].toString())
        assertEquals("""[{"name":"demo.T.x","via":"manual"}]""", scanned["coverage"].jsonObject.getValue("pages").jsonArray.single().jsonObject.getValue("tests").toString())
        assertEquals(scanned.json, get("/projects/1/coverage").json)
    }

    @Test fun `a new project is suggested, made and checked`() = api {
        val found = post("/setup/repository", """{ "url": "${repo.url}" }""")
        assertEquals("main", found.string("branch"))
        assertEquals(listOf("web"), found["folders"].jsonArray.map { it.jsonObject.getValue("path").jsonPrimitive.content })
        val text = file.readText().replace("Demo", "My shop")
        val made = post("/setup/project", kotlinx.serialization.json.buildJsonObject { put("name", kotlinx.serialization.json.JsonPrimitive("My shop!")); put("text", kotlinx.serialization.json.JsonPrimitive(text)) }.toString())
        assertEquals(201, made.status)
        assertEquals("$home/projects/my-shop/runner.yaml", made.string("configPath"))
        assertEquals(422, post("/setup/project", """{ "name": "x", "text": "project: [" }""").status)
        val checks = get("/projects/1/check").list.associate { it.getValue("name").jsonPrimitive.content to it.getValue("status").jsonPrimitive.content }
        assertEquals("OK", checks["Repository mono"]); assertEquals("OK", checks["Folder e2e"]); assertEquals("WARN", checks["Repeating single tests"])
    }

    @Test fun `a removed project leaves the list and comes back with its runs`() = api {
        val run = finishedRun()
        assertEquals(204, post("/projects/1/remove").status)
        assertEquals("[]", get("/projects").text)
        assertEquals("1", addProject().string("id"))
        assertEquals("$run", get("/runs?project=1").list.single().getValue("id").jsonPrimitive.content)
    }

    @Test fun `changes since the last green run and the report as a file`() = api {
        val report = file("report.txt")
        repo.commit("e2e/report.txt" to "<testsuite><testcase classname='A' name='x'/></testsuite>")
        val green = finishedRun()
        repo.commit("web/a.txt" to "1"); repo.commit("e2e/report.txt" to report)
        val red = finishedRun()
        val changes = get("/runs/$red/changes")
        assertEquals("$green", changes.string("since"))
        assertEquals(1, changes["folders"].jsonArray.single().jsonObject.getValue("commits").jsonArray.size)
        val html = get("/runs/$red/report.html")
        assertContains(html.response.headers["Content-Disposition"]!!, "Demo-run-$red.html")
        assertContains(html.text, "Boom"); assertContains(html.text, "All tests")
        assertFalse("<script" in html.text)
    }

    private fun file(name: String) = repo.dir.resolve("e2e/$name").readText()
}
