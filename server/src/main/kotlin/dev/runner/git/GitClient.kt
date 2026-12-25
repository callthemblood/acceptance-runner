package dev.runner.git

import dev.runner.process.ProcessRunner
import dev.runner.process.SecretMask
import dev.runner.process.awaitOrStop
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.createDirectories
import kotlin.io.path.createParentDirectories
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists

@Serializable data class Commit(val sha: String, val author: String, val at: String, val title: String)
data class Branch(val name: String, val sha: String)
class GitException(message: String) : Exception(message)

/** Keeps a mirror of every repository below [home] and checks commits out of it. Never writes to the repository itself. */
class GitClient(home: Path, private val processes: ProcessRunner) {
    private val mirrors = home.resolve("mirrors")
    private val locks = ConcurrentHashMap<String, Mutex>()

    suspend fun fetch(url: String) = locked(url) {
        val mirror = mirror(url)
        if (mirror.exists()) remote(url, mirror, "fetch", "--prune", "--force", "--quiet", "origin")
        else {
            mirrors.createDirectories()
            val fresh = Files.createTempDirectory(mirrors, "new-")
            try {
                remote(url, mirrors, "clone", "--mirror", "--quiet", "--", url, fresh.toString())
                Files.move(fresh, mirror, StandardCopyOption.ATOMIC_MOVE)
            } finally {
                @OptIn(ExperimentalPathApi::class) fresh.deleteRecursively()
            }
        }
    }

    suspend fun branches(url: String): List<Branch> = withContext(Dispatchers.IO) {
        local(mirror(url), "for-each-ref", "--sort=refname", "--format=%(objectname) %(refname)", "refs/heads").map {
            Branch(it.substringAfter(" refs/heads/"), it.substringBefore(' '))
        }
    }

    /** The full SHA of the last commit on [branch], as of the last fetch. */
    suspend fun resolve(url: String, branch: String): String =
        branches(url).firstOrNull { it.name == branch }?.sha ?: throw GitException("Branch \"$branch\" was not found.")

    /** The branch that a fresh clone would show. */
    suspend fun defaultBranch(url: String): String? = withContext(Dispatchers.IO) {
        val head = git(mirror(url), "symbolic-ref", "--short", "HEAD").takeIf { it.first == 0 }?.second?.lastOrNull()
        val all = branches(url).map { it.name }
        head?.takeIf { it in all } ?: listOf("main", "master", "develop").firstOrNull { it in all } ?: all.firstOrNull()
    }

    /** Names of the files of [sha] below [path], relative to the repository. */
    suspend fun files(url: String, sha: String, path: String = "/"): List<String> = withContext(Dispatchers.IO) {
        local(mirror(url), "ls-tree", "-r", "--name-only", "--full-tree", sha, *listOfNotNull(path.trim('/').ifEmpty { null }?.let { "$it/" }).toTypedArray())
    }

    suspend fun text(url: String, sha: String, file: String): String = withContext(Dispatchers.IO) { local(mirror(url), "show", "$sha:$file").joinToString("\n") }

    /** Whether any file of [sha] below [path] holds [word]. */
    suspend fun holds(url: String, sha: String, word: String, path: String): Boolean = withContext(Dispatchers.IO) {
        git(mirror(url), "grep", "-q", "-F", "-e", word, sha, "--", path.trim('/').ifEmpty { "." }).first == 0
    }

    /** Commits of [to] that [from] does not have, newest first. With [path], only those that touch it. */
    suspend fun log(url: String, from: String, to: String, path: String, most: Int): List<Commit> = withContext(Dispatchers.IO) {
        local(mirror(url), "log", "--no-merges", "--format=%H%x1f%an%x1f%aI%x1f%s", "-n", "$most", "$from..$to", "--", path.trim('/').ifEmpty { "." }).mapNotNull { line ->
            line.split('\u001f', limit = 4).takeIf { it.size == 4 }?.let { (sha, author, at, title) -> Commit(sha, author, at, title) }
        }
    }

    /** Puts the files of [sha] into [target] as a repository of its own, without a branch. */
    suspend fun checkout(url: String, sha: String, target: Path) = locked(url) {
        target.createParentDirectories()
        local(mirrors, "clone", "--quiet", "--no-checkout", "--", mirror(url).toString(), target.toString())
        local(target, "checkout", "--quiet", "--detach", sha)
        // Without this, a push from the tests would end up in the mirror.
        local(target, "remote", "remove", "origin")
        Unit
    }

    private suspend fun <T> locked(url: String, block: suspend () -> T): T =
        withContext(Dispatchers.IO) { locks.computeIfAbsent(url) { Mutex() }.withLock { block() } }

    private fun mirror(url: String): Path =
        mirrors.resolve(MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).joinToString("") { "%02x".format(it) })

    private suspend fun remote(url: String, dir: Path, vararg args: String) {
        val (code, output) = git(dir, *args)
        if (code == 0) return
        val shown = withoutPassword(url)
        if (output.any { line -> NO_ACCESS.any { line.contains(it, ignoreCase = true) } }) {
            throw GitException("Git has no access to $shown. Check the key or sign-in on this computer.")
        }
        throw GitException("Git could not read $shown. ${reason(output).replace(url, shown)}".trim())
    }

    private suspend fun local(dir: Path, vararg args: String): List<String> {
        val (code, output) = git(dir, *args)
        if (code != 0) throw GitException("Git could not ${args.first()}. ${reason(output)}".trim())
        return output
    }

    private suspend fun git(dir: Path, vararg args: String): Pair<Int, List<String>> {
        val output = mutableListOf<String>()
        val code = processes.start(listOf("git", *SLOW_NETWORK, *args), dir, ENVIRONMENT, SecretMask(emptyList())) { synchronized(output) { output += it } }.awaitOrStop()
        return code to synchronized(output) { output.toList() }
    }

    private fun reason(output: List<String>) =
        (output.lastOrNull { it.startsWith("fatal:") || it.startsWith("error:") } ?: output.lastOrNull()).orEmpty().removePrefix("fatal: ").removePrefix("error: ")

    private companion object {
        /** Git must fail rather than ask: nobody would see the question. */
        val ENVIRONMENT = mapOf(
            "GIT_TERMINAL_PROMPT" to "0", "GIT_ASKPASS" to "true", "SSH_ASKPASS" to "true", "GCM_INTERACTIVE" to "never",
            "GIT_SSH_COMMAND" to "ssh -o BatchMode=yes -o ConnectTimeout=20", "LC_ALL" to "C",
        )
        val SLOW_NETWORK = arrayOf("-c", "http.lowSpeedLimit=1000", "-c", "http.lowSpeedTime=60")
        val NO_ACCESS = listOf(
            "Authentication failed", "could not read Username", "could not read Password", "terminal prompts disabled", "Permission denied",
            "Repository not found", "access rights", "error: 401", "error: 403", "Host key verification failed", "invalid credentials",
        )
    }
}

/** The address without the password some people keep in it. */
fun withoutPassword(url: String): String = url.replace(Regex("^([a-z+]+://)[^/@]*@"), "$1")
