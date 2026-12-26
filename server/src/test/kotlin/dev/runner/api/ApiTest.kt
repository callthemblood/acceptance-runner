package dev.runner.api

import dev.runner.App
import dev.runner.git.TestRepository
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.time.Duration.Companion.seconds

/** The whole server without a port, on a project with one local repository. */
abstract class ApiTest {
    @TempDir lateinit var temp: Path
    protected lateinit var app: App
    protected lateinit var repo: TestRepository
    protected val file: Path get() = temp.resolve("project/runner.yaml")
    protected val home: Path get() = temp.resolve("home")
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    @BeforeTest fun open() {
        app = App(home, emptyMap())
        app.queue.start(scope)
        repo = TestRepository(temp.resolve("repo"))
        repo.commit(
            "e2e/run.sh" to "echo running\nmkdir -p out; echo shot > shot.png\ncat report.txt > out/r.xml\n",
            "e2e/report.txt" to "<testsuite><testcase classname='A' name='x'/><testcase classname='A' name='y'><failure message='Boom'/><system-out>[[ATTACHMENT|../shot.png]]</system-out></testcase></testsuite>",
            "web/angular.json" to "{}",
        )
        file.toFile().parentFile.mkdirs()
        file.writeText("""
            project: Demo # mine
            repos:
              mono: { url: "${repo.url}", branch: main }
            folders:
              e2e: { repo: mono, path: e2e, use: tests, framework: selenium, run: sh run.sh, results: out/*.xml }
        """.trimIndent() + "\n")
    }
    @AfterTest fun close() { runBlocking { scope.coroutineContext.job.cancelAndJoin() }; app.close() }

    protected class Answer(val response: HttpResponse, val text: String) {
        val status get() = response.status.value
        val json: JsonElement get() = Json.parseToJsonElement(text)
        val obj: JsonObject get() = json.jsonObject
        operator fun get(field: String) = obj.getValue(field)
        fun string(field: String) = get(field).jsonPrimitive.content
        val list get() = json.jsonArray.map { it.jsonObject }
    }
    protected class Api(private val client: HttpClient) {
        suspend fun call(method: String, path: String, body: String? = null, change: HttpRequestBuilder.() -> Unit = {}): Answer {
            val response = client.request(path) {
                this.method = HttpMethod.parse(method)
                header(HttpHeaders.Host, "127.0.0.1:7070")
                if (body != null) { contentType(ContentType.Application.Json); setBody(body) }
                change()
            }
            return Answer(response, response.bodyAsText())
        }
        suspend fun get(path: String) = call("GET", "/api$path")
        suspend fun post(path: String, body: String = "{}") = call("POST", "/api$path", body)
        suspend fun put(path: String, body: String) = call("PUT", "/api$path", body)
    }

    protected fun api(block: suspend Api.() -> Unit) = testApplication {
        application { runner(app, port = 7070) }
        Api(client).block()
    }
    protected suspend fun Api.addProject() = post("/projects", """{ "configPath": "$file" }""")
    protected suspend fun Api.approve() = post("/projects/1/commands/approve", """{ "hash": "${startRun().string("hash")}" }""")
    protected suspend fun Api.startRun() = post("/runs", """{ "projectId": 1, "refs": { "e2e": "main" }, "testsFolder": "e2e", "environment": null, "selection": { "type": "all" }, "confirmed": false }""")
    /** Adds the project, approves its commands and waits for the end of one run. */
    protected suspend fun Api.finishedRun(): Int {
        if (get("/projects").list.isEmpty()) { addProject(); approve() }
        val id = startRun()["id"].jsonPrimitive.int
        withTimeout(20.seconds) { while (get("/runs/$id").string("status") in listOf("QUEUED", "RUNNING")) delay(20) }
        return id
    }
}
