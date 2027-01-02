package dev.freedive

import android.content.Context
import java.text.Normalizer

private val phraseCharacters = Regex("""[\p{L}\p{M}\p{N} '’.,!?¿¡؟。，！？।-]+""")
private val letter = Regex("""\p{L}""")

private fun phraseKey(value: String) = if (value.length in 1..96) {
    Normalizer.normalize(value.trim(' '), Normalizer.Form.NFC)
} else null

// Use the same spelling for saving and lookup. Preserve case and punctuation.
internal fun phraseName(value: String): String? {
    val name = phraseKey(value) ?: return null
    if (!phraseCharacters.matches(name) || !letter.containsMatchIn(name)) return null
    if (isAppRequest(name) || isMapRequest(name) || parseCommand(name) != null) return null
    if (suggestCommand(name) { false } != null) return null
    return name
}

internal class PersonalPhrases(context: Context) {
    private val saved = context.getSharedPreferences("personal_phrases", Context.MODE_PRIVATE)

    operator fun get(value: String): Destination? {
        val key = phraseKey(value) ?: return null
        val name = saved.getString(key, null) ?: return null
        // A built-in command added after the phrase was saved still wins.
        if (phraseName(key) == null) return null
        return Destination.entries.firstOrNull { it.name == name }
    }

    val entries get() = saved.all.keys.sorted().map { it to get(it) }

    fun add(value: String, destination: Destination): Boolean {
        val key = phraseName(value) ?: return false
        if (saved.contains(key)) return false
        saved.edit().putString(key, destination.name).apply()
        return true
    }

    fun forget(name: String) {
        saved.edit().remove(name).apply()
    }

    // Only phrases that still resolve are exported. Inactive entries have no destination to restore.
    fun export(): List<Pair<String, Destination>> =
        entries.mapNotNull { (name, target) -> target?.let { name to it } }

    // Existing phrases are never overwritten. A repeated phrase in the same file counts as a duplicate.
    fun import(entries: List<PhraseEntry>): PhraseImport {
        var added = 0
        var duplicates = 0
        var invalid = 0
        val pending = LinkedHashMap<String, String>()
        for (entry in entries) {
            val key = phraseName(entry.phrase)
            if (key == null) {
                invalid++
                continue
            }
            val target = Destination.entries.firstOrNull { it.name == entry.destination }
            if (target == null) {
                invalid++
                continue
            }
            if (saved.contains(key) || pending.containsKey(key)) {
                duplicates++
                continue
            }
            pending[key] = target.name
            added++
        }
        if (pending.isNotEmpty()) saved.edit().apply {
            for ((key, target) in pending) putString(key, target)
        }.apply()
        return PhraseImport(added, duplicates, invalid)
    }
}
