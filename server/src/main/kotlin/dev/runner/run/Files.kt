package dev.runner.run

import java.nio.file.FileSystems
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.name

/** Files below [folder] that match [pattern], sorted. A folder means everything in it. An absolute path means that file. */
fun findFiles(folder: Path, pattern: String): List<Path> {
    if (pattern.startsWith("/")) return listOf(Path.of(pattern)).filter { it.isRegularFile() }
    val hasWildcard = pattern.any { it in "*?[{" }
    val glob = if (!hasWildcard && folder.resolve(pattern).isDirectory()) "$pattern/**" else pattern
    // In Java `a/**/b` does not match `a/b`, unlike everywhere else.
    val matchers = listOf(glob, glob.replace("**/", "")).distinct().map { FileSystems.getDefault().getPathMatcher("glob:$it") }
    val found = mutableListOf<Path>()
    Files.walkFileTree(folder, object : SimpleFileVisitor<Path>() {
        override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes) =
            if (dir.name == "node_modules" || dir.name == ".git") FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE
        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
            if (attrs.isRegularFile && matchers.any { it.matches(folder.relativize(file)) }) found.add(file)
            return FileVisitResult.CONTINUE
        }
        override fun visitFileFailed(file: Path, exc: java.io.IOException) = FileVisitResult.CONTINUE
    })
    return found.sorted()
}

/** True when [path] exists and, with links followed, is still below [folder]. */
fun isBelow(path: Path, folder: Path): Boolean = try {
    path.toRealPath().startsWith(folder.toRealPath())
} catch (_: java.io.IOException) {
    false
}
