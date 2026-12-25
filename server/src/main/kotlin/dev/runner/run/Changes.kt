package dev.runner.run

import dev.runner.config.FolderUse
import dev.runner.config.ProjectConfig
import dev.runner.git.Commit
import dev.runner.git.GitClient
import dev.runner.git.GitException
import dev.runner.git.withoutPassword
import dev.runner.store.RunStore
import kotlinx.serialization.Serializable

/** [web]: the page of a commit, with the commit's number to be added, when the address says where that is. [more]: there are more than those listed. */
@Serializable data class FolderChanges(val folder: String, val app: Boolean, val commits: List<Commit>, val more: Boolean, val web: String?)
/** What changed in the code since [since], the last run where everything passed. Null when there is none. */
@Serializable data class Changes(val since: Long?, val sinceAt: String?, val folders: List<FolderChanges>)

private const val SHOWN = 20

suspend fun changes(store: RunStore, git: GitClient, run: Run, config: ProjectConfig?): Changes {
    val green = store.lastGreen(run) ?: return Changes(null, null, emptyList())
    val folders = run.refs.mapNotNull { ref ->
        val folder = config?.folders?.get(ref.folder) ?: return@mapNotNull null
        val url = config.repos.getValue(folder.repo).url
        val before = green.refs.firstOrNull { it.folder == ref.folder }?.sha ?: return@mapNotNull null
        val now = ref.sha ?: return@mapNotNull null
        // A commit may be gone after someone rewrote the branch.
        val commits = try { if (before == now) emptyList() else git.log(url, before, now, folder.path, SHOWN + 1) } catch (_: GitException) { return@mapNotNull null }
        FolderChanges(ref.folder, folder.use == FolderUse.APP, commits.take(SHOWN), commits.size > SHOWN, commitPage(url))
    }
    return Changes(green.id, green.createdAt.toString(), folders)
}

/** `git@github.com:team/app.git` to `https://github.com/team/app/commit/`. */
fun commitPage(url: String): String? {
    val (host, path) = Regex("""^(?:https?://|ssh://)?(?:[^@/]+@)?([\w.-]+)(?::\d+/|[:/])(.+?)(?:\.git)?/?$""").find(withoutPassword(url))?.destructured ?: return null
    return when {
        "bitbucket" in host -> "https://$host/$path/commits/"
        "gitlab" in host -> "https://$host/$path/-/commit/"
        "github" in host -> "https://$host/$path/commit/"
        else -> null
    }
}
