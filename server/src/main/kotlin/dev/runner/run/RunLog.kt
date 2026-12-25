package dev.runner.run

import java.io.BufferedWriter
import java.nio.file.Path
import kotlin.io.path.bufferedReader
import kotlin.io.path.bufferedWriter
import kotlin.io.path.createDirectories
import kotlin.io.path.exists

const val TESTS_LOG = "tests"
const val APPLICATION_LOG = "application"

/** Writes the two logs of a run to files. Lines must already be without secrets. */
class RunLog(private val dir: Path, private val emit: (RunEvent) -> Unit) : AutoCloseable {
    private class Open(val writer: BufferedWriter) { var lines = 0 }
    private val open = mutableMapOf<String, Open>()
    private var closed = false

    @Synchronized fun write(source: String, line: String) {
        // A child left in the background may still write after the end.
        if (closed) return
        val log = open.getOrPut(source) { dir.createDirectories(); Open(dir.resolve("$source.log").bufferedWriter()) }
        log.writer.write(line); log.writer.write("\n"); log.writer.flush()
        emit(RunEvent.Log(source, log.lines++, line))
    }

    @Synchronized override fun close() { closed = true; open.values.forEach { it.writer.close() } }

    companion object {
        /** The last [count] lines of a log and the number of the first of them. */
        fun tail(dir: Path, source: String, count: Int = 2000): Pair<Int, List<String>> {
            val file = dir.resolve("$source.log")
            if (!file.exists()) return 0 to emptyList()
            val last = ArrayDeque<String>()
            var total = 0
            file.bufferedReader().useLines { lines -> for (line in lines) { total++; last += line; if (last.size > count) last.removeFirst() } }
            return total - last.size to last.toList()
        }
    }
}
