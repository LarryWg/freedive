package dev.freedive

import android.content.Context
import androidx.core.content.edit
import java.io.File
import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.Executors

private const val HISTORY_LIMIT = 50
private const val HISTORY_STEPS = 40
private const val HISTORY_TEXT = 120
private const val HISTORY_VERSION = "1"

internal enum class TaskOutcome { DONE, CHECK, ANSWERED, STOPPED, FAILED }

// Only the goal and labels Pip acted on. No screen rows, typed text, answers or images.
internal data class TaskRecord(
    val goal: String,
    val started: Long,
    val duration: Long,
    val outcome: TaskOutcome,
    val reason: String?,
    val model: String,
    val stepCount: Int,
    val steps: List<String>,
    // One entry per step. Null marks a step a routine cannot repeat on its own.
    val moves: List<RoutineStep?> = emptyList()
)

internal fun AgentJournal.record(
    goal: String, started: Long, duration: Long, outcome: TaskOutcome, reason: String?, model: String
) = TaskRecord(goal.trim().take(512), started, duration.coerceAtLeast(0), outcome,
    reason?.takeIf { it.matches(Regex("[a-z0-9_]{1,64}")) }, model.take(HISTORY_TEXT), steps.size,
    steps.take(HISTORY_STEPS).map { it.take(HISTORY_TEXT) },
    moves.take(HISTORY_STEPS).map { move -> move?.takeIf { it.replayable } })

internal class TaskHistoryStore(private val file: File, private val limit: Int = HISTORY_LIMIT) {
    fun load(): List<TaskRecord> = synchronized(lock) {
        val lines = try {
            if (file.isFile) file.readLines() else return emptyList()
        } catch (_: IOException) {
            return emptyList()
        }
        if (lines.firstOrNull() != HISTORY_VERSION) return emptyList()
        lines.drop(1).mapNotNull(::decode).take(limit)
    }

    fun add(record: TaskRecord) = synchronized(lock) { save(listOf(record) + load()) }

    fun clear() = synchronized(lock) { file.delete() }

    private fun save(records: List<TaskRecord>) {
        val temp = File(file.path + ".tmp")
        try {
            file.parentFile?.mkdirs()
            temp.writeText((listOf(HISTORY_VERSION) + records.take(limit).map(::encode)).joinToString("\n"))
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (_: IOException) {
            temp.delete()
        }
    }

    private companion object {
        val lock = Any()

        fun String.enc(): String = URLEncoder.encode(this, "UTF-8")
        fun String.dec(): String = URLDecoder.decode(this, "UTF-8")

        fun encode(record: TaskRecord) = with(record) {
            listOf(goal.enc(), "$started", "$duration", outcome.name, reason.orEmpty(), model.enc(), "$stepCount",
                steps.joinToString(",") { it.enc() }, moves.joinToString(",") { it?.encode() ?: "-" }).joinToString("\t")
        }

        fun decode(line: String): TaskRecord? = runCatching {
            val f = line.split('\t')
            if (f.size != 8 && f.size != 9) return null
            val moves = f.getOrNull(8)?.takeIf { it.isNotEmpty() }?.split(',')?.map { if (it == "-") null else decodeStep(it) }
            TaskRecord(f[0].dec().ifBlank { return null }, f[1].toLong(), f[2].toLong(), TaskOutcome.valueOf(f[3]),
                f[4].ifEmpty { null }, f[5].dec(), f[6].toInt(),
                if (f[7].isEmpty()) emptyList() else f[7].split(',').map { it.dec() }, moves.orEmpty())
        }.getOrNull()
    }
}

internal val historyWrites = Executors.newSingleThreadExecutor()

internal val Context.taskHistory get() = TaskHistoryStore(File(noBackupFilesDir, "task_history"))

internal var Context.keepTaskHistory: Boolean
    get() = getSharedPreferences("control_options", Context.MODE_PRIVATE).getBoolean("task_history", false)
    set(value) {
        getSharedPreferences("control_options", Context.MODE_PRIVATE).edit { putBoolean("task_history", value) }
        if (!value) clearTaskHistory {}
    }

// One thread keeps writes, clears and reads in order and off the main thread.
internal fun Context.recordTask(record: TaskRecord) {
    if (!keepTaskHistory) return
    val store = taskHistory
    historyWrites.execute { store.add(record) }
}

internal fun Context.loadTaskHistory(ready: (List<TaskRecord>) -> Unit) {
    val store = taskHistory
    historyWrites.execute {
        val records = store.load()
        mainExecutor.execute { ready(records) }
    }
}

internal fun Context.clearTaskHistory(done: () -> Unit) {
    val store = taskHistory
    historyWrites.execute {
        store.clear()
        mainExecutor.execute(done)
    }
}
