package dev.freedive

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import androidx.core.content.edit
import java.io.File
import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.file.Files
import java.nio.file.StandardCopyOption

private const val ROUTINE_LIMIT = 20
private const val ROUTINE_STEPS = 12
private const val ROUTINE_NAME = 60
private const val ROUTINE_VERSION = "1"
private const val ROUTINE_SHORTCUTS = 4
internal const val RUN_ROUTINE = "dev.freedive.quick.RUN_ROUTINE"
internal const val ROUTINE_ID = "routine"

internal enum class RoutineKind { OPEN, TAP, SCROLL, BACK, HOME }

// A navigation step Pip took without approval. Never typed text, answers or screen rows.
internal data class RoutineStep(val kind: RoutineKind, val label: String = "", val pkg: String = "") {
    val replayable get() = when (kind) {
        RoutineKind.OPEN -> packageName.matches(pkg) && label.length <= 120 && validAgentGoal(label)
        RoutineKind.TAP -> packageName.matches(pkg) && label.length <= 120 && validAgentGoal(label) &&
            !label.riskyControl()
        RoutineKind.SCROLL -> packageName.matches(pkg) && ScrollDirection.entries.any { it.name == label }
        RoutineKind.BACK -> packageName.matches(pkg) && label.isEmpty()
        RoutineKind.HOME -> label.isEmpty() && pkg.isEmpty()
    }

    private companion object {
        val packageName = Regex("""[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z0-9_]+)+""")
    }
}

internal data class Routine(val id: Long, val name: String, val goal: String, val steps: List<RoutineStep>)

// Any typed, approved or unsupported step keeps only the goal.
internal fun TaskRecord.toRoutine(name: String, id: Long): Routine? {
    if (outcome != TaskOutcome.DONE || !validAgentGoal(goal)) return null
    val title = name.trim().replace(Regex("""\s+"""), " ").take(ROUTINE_NAME).ifBlank { goal.take(ROUTINE_NAME) }
    val replay = moves.takeIf { it.isNotEmpty() && it.size == stepCount && it.size <= ROUTINE_STEPS }
        ?.map { it?.takeIf(RoutineStep::replayable) ?: return Routine(id, title, goal, emptyList()) }
    return Routine(id, title, goal, replay.orEmpty())
}

// Only an unchanged, unique and direct label can run without the model.
internal fun AgentScreen.routineAction(step: RoutineStep, goal: String): AgentAction? {
    if (!step.replayable || source.packageName != step.pkg || source.requiresPerson() ||
        source.editorSizes.any { it > 0 } || source.targets.any { it.editor && it.editorFocused }) return null
    return when (step.kind) {
        RoutineKind.TAP -> {
            if (source.targets.count { it.available && it.label.equals(step.label, true) } != 1) return null
            val item = items.singleOrNull { it.label.equals(step.label, true) }?.takeIf { it.label == step.label }
                ?: return null
            if (item.label.riskyControl() || item.tapDecision(goal, screen = source) != Decision.DIRECT) return null
            AgentAction.Tap(item.id)
        }
        RoutineKind.SCROLL -> {
            val direction = ScrollDirection.valueOf(step.label)
            items.singleOrNull { direction in it.target.scrollActions }?.let { AgentAction.Scroll(direction, it.id) }
        }
        else -> null
    }
}

internal class RoutineStore(private val file: File, private val limit: Int = ROUTINE_LIMIT) {
    fun load(): List<Routine> = synchronized(lock) {
        val lines = try {
            if (file.isFile) file.readLines() else return emptyList()
        } catch (_: IOException) {
            return emptyList()
        }
        if (lines.firstOrNull() != ROUTINE_VERSION) return emptyList()
        lines.drop(1).mapNotNull(::decode).distinctBy { it.id }.take(limit)
    }

    // A full list is left as it is. The person chooses what to delete.
    fun add(routine: Routine): Boolean = synchronized(lock) {
        val saved = load()
        if (saved.size >= limit || saved.any { it.id == routine.id }) return false
        save(listOf(routine) + saved)
    }

    fun rename(id: Long, name: String): Boolean = synchronized(lock) {
        val title = name.trim().replace(Regex("""\s+"""), " ").take(ROUTINE_NAME)
        val saved = load()
        if (title.isEmpty() || saved.none { it.id == id }) return false
        save(saved.map { if (it.id == id) it.copy(name = title) else it })
    }

    fun delete(id: Long): Boolean = synchronized(lock) {
        val saved = load()
        saved.any { it.id == id } && save(saved.filter { it.id != id })
    }

    private fun save(routines: List<Routine>): Boolean {
        val temp = File(file.path + ".tmp")
        return try {
            file.parentFile?.mkdirs()
            temp.writeText((listOf(ROUTINE_VERSION) + routines.take(limit).map(::encode)).joinToString("\n"))
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            true
        } catch (_: IOException) {
            temp.delete()
            false
        }
    }

    private companion object {
        val lock = Any()

        fun String.enc(): String = URLEncoder.encode(this, "UTF-8")
        fun String.dec(): String = URLDecoder.decode(this, "UTF-8")

        fun encode(routine: Routine) = with(routine) {
            listOf("$id", name.enc(), goal.enc(), steps.joinToString(",") { it.encode() }).joinToString("\t")
        }

        fun decode(line: String): Routine? = runCatching {
            val f = line.split('\t')
            if (f.size != 4) return null
            val goal = f[2].dec()
            val steps = if (f[3].isEmpty()) emptyList() else f[3].split(',').map { decodeStep(it) ?: return null }
            if (!validAgentGoal(goal) || steps.size > ROUTINE_STEPS) return null
            Routine(f[0].toLong(), f[1].dec().ifBlank { return null }.take(ROUTINE_NAME), goal, steps)
        }.getOrNull()
    }
}

internal fun RoutineStep.encode() = listOf(kind.name, URLEncoder.encode(label, "UTF-8"), URLEncoder.encode(pkg, "UTF-8"))
    .joinToString(":")

internal fun decodeStep(text: String): RoutineStep? = runCatching {
    val (kind, label, pkg) = text.split(':').takeIf { it.size == 3 } ?: return null
    RoutineStep(RoutineKind.valueOf(kind), URLDecoder.decode(label, "UTF-8"), URLDecoder.decode(pkg, "UTF-8"))
        .takeIf { it.replayable }
}.getOrNull()

internal val Context.routines get() = RoutineStore(File(noBackupFilesDir, "routines"))

internal var Context.routineShortcuts: Boolean
    get() = getSharedPreferences("control_options", Context.MODE_PRIVATE).getBoolean("routine_shortcuts", false)
    set(value) = getSharedPreferences("control_options", Context.MODE_PRIVATE).edit { putBoolean("routine_shortcuts", value) }

internal fun Context.loadRoutines(ready: (List<Routine>) -> Unit) = changeRoutines({ false }) { _, saved -> ready(saved) }

// A change also refreshes the launcher shortcuts.
internal fun Context.changeRoutines(change: RoutineStore.() -> Boolean, ready: (Boolean, List<Routine>) -> Unit = { _, _ -> }) {
    val app = applicationContext
    val store = routines
    historyWrites.execute {
        val changed = store.change()
        val saved = store.load()
        if (changed) app.publishRoutineShortcuts(saved)
        app.mainExecutor.execute { ready(changed, saved) }
    }
}

internal fun Context.routineStep(step: RoutineStep): String = when (step.kind) {
    RoutineKind.OPEN -> getString(R.string.agent_open, step.label)
    RoutineKind.TAP -> getString(R.string.agent_tap, step.label)
    RoutineKind.SCROLL -> getString(R.string.agent_scroll, step.label.lowercase())
    RoutineKind.BACK -> getString(SystemNavigation.BACK.label)
    RoutineKind.HOME -> getString(SystemNavigation.HOME.label)
}

private fun Context.publishRoutineShortcuts(saved: List<Routine>) {
    val manager = getSystemService(ShortcutManager::class.java) ?: return
    try {
        val room = (manager.maxShortcutCountPerActivity - manager.manifestShortcuts.size).coerceAtMost(ROUTINE_SHORTCUTS)
        val shown = if (routineShortcuts) saved.take(room.coerceAtLeast(0)) else emptyList()
        val wanted = shown.map { "routine_${it.id}" }.toSet()
        val old = (manager.dynamicShortcuts + manager.pinnedShortcuts).map { it.id }
            .filter { it.startsWith("routine_") && it !in wanted }.distinct()
        if (old.isNotEmpty()) {
            manager.removeDynamicShortcuts(old)
            val deleted = old.filter { id -> saved.none { "routine_${it.id}" == id } }
            if (deleted.isNotEmpty()) manager.disableShortcuts(deleted, getString(R.string.routine_deleted))
        }
        if (shown.isEmpty()) return
        manager.addDynamicShortcuts(shown.map { routine ->
            ShortcutInfo.Builder(this, "routine_${routine.id}")
                .setShortLabel(routine.name.take(25))
                .setLongLabel(routine.name)
                .setIcon(Icon.createWithResource(this, R.drawable.pip_shortcut_routine))
                .setIntent(Intent(RUN_ROUTINE).setClassName(this, "dev.freedive.PipEntry")
                    .putExtra(ROUTINE_ID, routine.id))
                .build()
        })
    } catch (_: RuntimeException) {
        // A launcher can reject or rate limit shortcuts. Routines still run from Settings.
    }
}
