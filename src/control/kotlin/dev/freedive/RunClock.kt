package dev.freedive

// Counts working time only. Waiting for the user is free, up to a wall-clock backstop.
internal class RunClock(private val limit: Long, private val now: () -> Long) {
    private val began = now()
    private var spent = 0L
    private var since: Long? = began

    @Synchronized fun hold() {
        since?.let { spent += now() - it }
        since = null
    }

    @Synchronized fun resume() {
        if (since == null) since = now()
    }

    val remaining: Long @Synchronized get() {
        val time = now()
        val working = spent + (since?.let { time - it } ?: 0L)
        return minOf(limit - working, limit * 3 - (time - began))
    }

    val expired get() = remaining <= 0
}
