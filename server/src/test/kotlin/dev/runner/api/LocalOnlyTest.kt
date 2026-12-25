package dev.runner.api

import io.ktor.client.request.header
import io.ktor.client.request.headers
import io.ktor.client.request.setBody
import kotlin.test.Test
import kotlin.test.assertEquals

class LocalOnlyTest : ApiTest() {
    @Test fun `another host name is refused`() = api {
        for (host in listOf("evil.example.com", "evil.example.com:7070", "127.0.0.1:80", "localhost.evil.example.com:7070")) {
            assertEquals(403, call("GET", "/api/projects") { headers { remove("Host"); append("Host", host) } }.status, host)
        }
        assertEquals(200, call("GET", "/api/projects") { headers { remove("Host"); append("Host", "localhost:7070") } }.status)
    }

    @Test fun `another origin is refused`() = api {
        for (origin in listOf("https://evil.example.com", "null", "http://localhost:3000", "https://127.0.0.1:7070")) {
            assertEquals(403, call("POST", "/api/projects", "{}") { header("Origin", origin) }.status, origin)
        }
        assertEquals(200, call("GET", "/api/projects") { header("Origin", "http://127.0.0.1:7070") }.status)
    }

    @Test fun `a change must be sent as json`() = api {
        assertEquals(415, call("POST", "/api/projects/1/commands/approve") { header("Content-Type", "text/plain"); setBody("{}") }.status)
        assertEquals(415, call("POST", "/api/runs/1/stop").status)
    }

    @Test fun `other pages cannot put the interface into a frame`() = api {
        val headers = get("/projects").response.headers
        assertEquals("DENY", headers["X-Frame-Options"])
        assertEquals("nosniff", headers["X-Content-Type-Options"])
    }
}
