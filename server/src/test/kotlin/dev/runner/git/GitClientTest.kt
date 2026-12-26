package dev.runner.git

import com.sun.net.httpserver.HttpServer
import dev.runner.process.ProcessRunner
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.time.Duration.Companion.seconds

class GitClientTest {
    @TempDir lateinit var temp: Path
    private lateinit var repo: TestRepository
    private lateinit var git: GitClient

    @BeforeTest fun prepare() {
        repo = TestRepository(temp.resolve("repo"))
        git = GitClient(temp.resolve("home"), ProcessRunner())
    }

    @Test fun `lists branches with their commits`() = runBlocking {
        val first = repo.commit("a.txt" to "1")
        repo.branch("fix/filters")
        val second = repo.commit("a.txt" to "2")
        git.fetch(repo.url)
        assertEquals(listOf(Branch("fix/filters", second), Branch("main", first)), git.branches(repo.url))
        assertEquals(second, git.resolve(repo.url, "fix/filters"))
    }

    @Test fun `fetch sees new, moved and deleted branches`() = runBlocking {
        repo.commit("a.txt" to "1"); repo.branch("old"); repo.branch("main")
        git.fetch(repo.url)
        repo.git("branch", "-D", "old")
        repo.git("checkout", "-q", "--orphan", "other"); val other = repo.commit("b.txt" to "2"); repo.git("branch", "-f", "main", "other")
        git.fetch(repo.url)
        assertEquals(listOf(Branch("main", other), Branch("other", other)), git.branches(repo.url))
    }

    @Test fun `checks out an old commit after new ones`() = runBlocking {
        val old = repo.commit("a.txt" to "old")
        git.fetch(repo.url)
        repo.commit("a.txt" to "new", "b.txt" to "x")
        git.fetch(repo.url)
        val target = temp.resolve("work/1/repo")
        git.checkout(repo.url, old, target)
        assertEquals("old", target.resolve("a.txt").readText())
        assertFalse(target.resolve("b.txt").exists())
        assertEquals("new", repo.dir.resolve("a.txt").readText())
    }

    @Test fun `unknown branch is named`() = runBlocking {
        repo.commit("a.txt" to "1")
        git.fetch(repo.url)
        assertEquals("Branch \"x\" was not found.", assertFailsWith<GitException> { git.resolve(repo.url, "x") }.message)
    }

    @Test fun `a branch name is never read as an expression`() = runBlocking<Unit> {
        repo.commit("a.txt" to "1"); repo.commit("a.txt" to "2")
        git.fetch(repo.url)
        assertFailsWith<GitException> { git.resolve(repo.url, "main~1") }
    }

    @Test fun `missing repository is an error`() = runBlocking {
        val e = assertFailsWith<GitException> { git.fetch(temp.resolve("nothing").toString()) }
        assertContains(e.message!!, "nothing")
        assertEquals(emptyList(), temp.resolve("home/mirrors").toFile().list().orEmpty().toList())
    }

    @Test fun `two fetches of one repository do not collide`() = runBlocking {
        repo.commit("a.txt" to "1")
        (1..4).map { async { git.fetch(repo.url) } }.awaitAll()
        assertEquals(listOf("main"), git.branches(repo.url).map { it.name })
    }

    @Test fun `git never waits for a password`() = runTest(timeout = 20.seconds) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { it.responseHeaders.add("WWW-Authenticate", "Basic realm=\"demo\""); it.sendResponseHeaders(401, -1); it.close() }
        server.start()
        try {
            val e = assertFailsWith<GitException> { git.fetch("http://user:pass-word@127.0.0.1:${server.address.port}/demo.git") }
            assertContains(e.message!!, "no access")
            assertFalse("pass-word" in e.message!!, e.message)
        } finally { server.stop(0) }
    }
}
