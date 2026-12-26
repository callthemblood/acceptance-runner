package dev.runner.run

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** Passes the events of active runs to whoever listens. A new listener first gets what has already happened. */
class RunEvents(private val finished: (Long) -> RunEvent.Finished?) {
    private class Live {
        val stages = LinkedHashMap<Stage, RunEvent>()
        var progress: RunEvent? = null
        val logs = LinkedHashMap<String, ArrayDeque<RunEvent>>()
        val listeners = mutableSetOf<Channel<RunEvent>>()
        fun past() = stages.values + listOfNotNull(progress) + logs.values.flatten()
    }
    private val live = mutableMapOf<Long, Live>()

    /** A finished run must be stored before its [RunEvent.Finished] comes here. */
    @Synchronized fun emit(id: Long, event: RunEvent) {
        val run = live.getOrPut(id, ::Live)
        when (event) {
            is RunEvent.StageChanged -> run.stages[event.state.stage] = event
            is RunEvent.Progress -> run.progress = event
            is RunEvent.Log -> run.logs.getOrPut(event.source, ::ArrayDeque).let { it += event; if (it.size > KEPT) it.removeFirst() }
            is RunEvent.Finished -> live -= id
        }
        // A listener that is too slow is let go. The browser connects again and reads everything anew.
        run.listeners.removeAll { listener -> listener.trySend(event).isFailure.also { if (it) listener.close() } }
        if (event is RunEvent.Finished) run.listeners.forEach { it.close() }
    }

    /** Ends after [RunEvent.Finished]. */
    fun listen(id: Long): Flow<RunEvent> = flow {
        val channel = open(id)
        try { for (event in channel) emit(event) } finally { close(id, channel) }
    }

    @Synchronized private fun open(id: Long): Channel<RunEvent> {
        val channel = Channel<RunEvent>(CAPACITY)
        val run = live[id]
        val end = if (run == null) finished(id) else null
        if (end != null) { channel.trySend(end); channel.close(); return channel }
        val current = run ?: Live().also { live[id] = it }
        current.past().forEach { channel.trySend(it) }
        current.listeners += channel
        return channel
    }

    @Synchronized private fun close(id: Long, channel: Channel<RunEvent>) { live[id]?.listeners?.remove(channel) }

    private companion object { const val KEPT = 2000; const val CAPACITY = 20_000 }
}
