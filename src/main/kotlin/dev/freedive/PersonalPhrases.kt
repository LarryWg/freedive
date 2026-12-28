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

    // Entries whose phrase a newer built-in command has claimed are shown as
    // unavailable and left out: they could not be imported back either.
    fun exportText(): String =
        encodePhrases(entries.mapNotNull { (name, target) -> target?.let { name to it } })

    // Null means the file was not a phrases file and nothing was imported.
    // Otherwise every accepted entry goes through add(), so the saving
    // rules are enforced a second time at the moment of writing.
    fun importText(text: String): PhraseImportResult? {
        val decoded = decodePhrases(text, saved.all.keys) ?: return null
        var imported = 0
        for ((phrase, destination) in decoded.entries) {
            if (add(phrase, destination)) imported++
        }
        val unwritten = decoded.entries.size - imported
        return PhraseImportResult(imported, decoded.duplicates, decoded.rejected + unwritten)
    }
}

// A phrases file is a small JSON document a person can keep, copy between
// their own devices and read before importing. Nothing leaves the device:
// export writes only where the user points the system file picker, and
// import reads only the file the user picked.
internal const val MAX_PHRASE_FILE_LENGTH = 256_000

internal data class PhraseImportResult(
    val imported: Int,
    val duplicates: Int,
    val rejected: Int
)

internal class DecodedPhrases(
    val entries: List<Pair<String, Destination>>,
    val duplicates: Int,
    val rejected: Int
)

private fun StringBuilder.appendJsonString(value: String) {
    append('"')
    for (c in value) {
        when (c) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c)
        }
    }
    append('"')
}

internal fun encodePhrases(entries: List<Pair<String, Destination>>): String {
    val out = StringBuilder()
    out.append("{\"app\":\"freedive\",\"version\":1,\"phrases\":[")
    entries.forEachIndexed { index, (phrase, destination) ->
        if (index > 0) out.append(',')
        out.append("{\"phrase\":")
        out.appendJsonString(phrase)
        out.append(",\"destination\":\"")
        out.append(destination.name)
        out.append("\"}")
    }
    out.append("]}")
    return out.toString()
}

// Returns null when the file is not a Freedive phrases file at all, so a
// wrong or damaged file imports nothing. Inside a valid file, each entry is
// judged on its own: a phrase that breaks the saving rules or names an
// unknown destination is rejected, and one that is already saved (or listed
// twice) is a duplicate. Neither is ever written over an existing phrase.
internal fun decodePhrases(text: String, existing: Set<String>): DecodedPhrases? {
    if (text.length > MAX_PHRASE_FILE_LENGTH) return null
    val root = try {
        JsonParser(text).parse()
    } catch (_: IllegalArgumentException) {
        return null
    }
    val file = root as? Map<*, *> ?: return null
    if (file["app"] != "freedive" || file["version"] != 1.0) return null
    val list = file["phrases"] as? List<*> ?: return null
    val accepted = mutableListOf<Pair<String, Destination>>()
    val seen = existing.toMutableSet()
    var duplicates = 0
    var rejected = 0
    for (item in list) {
        val entry = item as? Map<*, *>
        val phrase = entry?.get("phrase") as? String
        val destination = (entry?.get("destination") as? String)?.let { name ->
            Destination.entries.firstOrNull { it.name == name }
        }
        val valid = phrase?.let { phraseName(it) }
        when {
            phrase == null || destination == null || valid == null -> rejected++
            !seen.add(valid) -> duplicates++
            else -> accepted += valid to destination
        }
    }
    return DecodedPhrases(accepted, duplicates, rejected)
}

// A small strict JSON reader for the phrases file. It refuses anything it
// cannot fully account for, including trailing content and deep nesting,
// instead of guessing at a damaged file.
private class JsonParser(private val text: String) {
    private var index = 0

    fun parse(): Any? {
        val value = value(0)
        skipWhitespace()
        if (index != text.length) fail()
        return value
    }

    private fun fail(): Nothing = throw IllegalArgumentException("Invalid JSON at $index")

    private fun skipWhitespace() {
        while (index < text.length && text[index] in " \t\n\r") index++
    }

    private fun value(depth: Int): Any? {
        if (depth > 32) fail()
        skipWhitespace()
        if (index >= text.length) fail()
        return when (val c = text[index]) {
            '{' -> obj(depth)
            '[' -> array(depth)
            '"' -> string()
            't' -> literal("true", true)
            'f' -> literal("false", false)
            'n' -> literal("null", null)
            else -> if (c == '-' || c.isDigit()) number() else fail()
        }
    }

    private fun obj(depth: Int): Map<String, Any?> {
        index++
        val entries = LinkedHashMap<String, Any?>()
        skipWhitespace()
        if (index < text.length && text[index] == '}') {
            index++
            return entries
        }
        while (true) {
            skipWhitespace()
            if (index >= text.length || text[index] != '"') fail()
            val key = string()
            skipWhitespace()
            if (index >= text.length || text[index] != ':') fail()
            index++
            entries[key] = value(depth + 1)
            skipWhitespace()
            if (index >= text.length) fail()
            when (text[index]) {
                ',' -> index++
                '}' -> {
                    index++
                    return entries
                }
                else -> fail()
            }
        }
    }

    private fun array(depth: Int): List<Any?> {
        index++
        val items = mutableListOf<Any?>()
        skipWhitespace()
        if (index < text.length && text[index] == ']') {
            index++
            return items
        }
        while (true) {
            items += value(depth + 1)
            skipWhitespace()
            if (index >= text.length) fail()
            when (text[index]) {
                ',' -> index++
                ']' -> {
                    index++
                    return items
                }
                else -> fail()
            }
        }
    }

    private fun string(): String {
        index++
        val out = StringBuilder()
        while (true) {
            if (index >= text.length) fail()
            val c = text[index]
            when {
                c == '"' -> {
                    index++
                    return out.toString()
                }
                c == '\\' -> {
                    index++
                    if (index >= text.length) fail()
                    when (text[index]) {
                        '"' -> out.append('"')
                        '\\' -> out.append('\\')
                        '/' -> out.append('/')
                        'b' -> out.append('\b')
                        'f' -> out.append('\u000C')
                        'n' -> out.append('\n')
                        'r' -> out.append('\r')
                        't' -> out.append('\t')
                        'u' -> {
                            if (index + 4 >= text.length) fail()
                            val hex = text.substring(index + 1, index + 5)
                            val code = hex.toIntOrNull(16) ?: fail()
                            out.append(code.toChar())
                            index += 4
                        }
                        else -> fail()
                    }
                    index++
                }
                c < ' ' -> fail()
                else -> {
                    out.append(c)
                    index++
                }
            }
        }
    }

    private fun number(): Double {
        val start = index
        if (text[index] == '-') index++
        while (index < text.length && text[index].isDigit()) index++
        if (index < text.length && text[index] == '.') {
            index++
            while (index < text.length && text[index].isDigit()) index++
        }
        if (index < text.length && text[index] in "eE") {
            index++
            if (index < text.length && text[index] in "+-") index++
            while (index < text.length && text[index].isDigit()) index++
        }
        return text.substring(start, index).toDoubleOrNull() ?: fail()
    }

    private fun literal(word: String, value: Any?): Any? {
        if (!text.startsWith(word, index)) fail()
        index += word.length
        return value
    }
}
