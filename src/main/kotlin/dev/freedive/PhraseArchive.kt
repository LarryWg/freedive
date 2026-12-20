package dev.freedive

import java.io.InputStream

internal const val PHRASE_ARCHIVE_VERSION = 1
internal const val PHRASE_ARCHIVE_BYTES = 64 * 1024
internal const val PHRASE_ARCHIVE_ITEMS = 500

internal data class PhraseImport(val added: Int = 0, val duplicates: Int = 0, val invalid: Int = 0)

internal data class PhraseEntry(val phrase: String, val destination: String)

// Reads at most limit bytes. Returns null when the file is larger, so a huge pick cannot exhaust memory.
internal fun InputStream.readBounded(limit: Int): ByteArray? {
    val out = java.io.ByteArrayOutputStream()
    val chunk = ByteArray(8192)
    while (true) {
        val count = read(chunk)
        if (count == -1) return out.toByteArray()
        if (out.size() + count > limit) return null
        out.write(chunk, 0, count)
    }
}

// A small, strict JSON codec. The archive is plain text so it can be inspected and edited by hand.
internal object PhraseArchive {
    fun encode(entries: List<Pair<String, Destination>>): String = buildString {
        append("{\"version\":").append(PHRASE_ARCHIVE_VERSION).append(",\"phrases\":[")
        entries.forEachIndexed { index, (phrase, target) ->
            if (index > 0) append(',')
            append("{\"phrase\":")
            quote(phrase)
            append(",\"destination\":")
            quote(target.name)
            append('}')
        }
        append("]}")
    }

    // Returns null when the text is not a phrase archive. Items keep their file order.
    fun decode(text: String): List<PhraseEntry>? {
        if (text.length > PHRASE_ARCHIVE_BYTES) return null
        val root = try {
            Json(text).document()
        } catch (_: IllegalArgumentException) {
            return null
        }
        val fields = root as? Map<*, *> ?: return null
        val version = fields["version"] as? Double ?: return null
        if (version != PHRASE_ARCHIVE_VERSION.toDouble()) return null
        val items = fields["phrases"] as? List<*> ?: return null
        if (items.size > PHRASE_ARCHIVE_ITEMS) return null
        val entries = mutableListOf<PhraseEntry>()
        for (item in items) {
            val row = item as? Map<*, *> ?: continue
            val phrase = row["phrase"] as? String ?: continue
            val destination = row["destination"] as? String ?: continue
            entries.add(PhraseEntry(phrase, destination))
        }
        // An empty list is a valid empty archive. A non-empty list with no usable row is not an archive.
        return if (items.isEmpty() || entries.isNotEmpty()) entries else null
    }

    private fun StringBuilder.quote(value: String) {
        append('"')
        for (char in value) when {
            char == '"' -> append("\\\"")
            char == '\\' -> append("\\\\")
            char == '\n' -> append("\\n")
            char == '\r' -> append("\\r")
            char == '\t' -> append("\\t")
            char < ' ' -> append("\\u").append(char.code.toString(16).padStart(4, '0'))
            else -> append(char)
        }
        append('"')
    }
}

// Strict reader for the archive shape. Rejects trailing data, duplicate keys and deep nesting.
private class Json(private val text: String) {
    private var at = 0

    fun document(): Any? {
        val value = value(0)
        space()
        require(at == text.length)
        return value
    }

    private fun space() {
        while (at < text.length && text[at] in " \t\r\n") at++
    }

    private fun value(depth: Int): Any? {
        require(depth <= 8)
        space()
        require(at < text.length)
        return when (val char = text[at]) {
            '{' -> objectValue(depth)
            '[' -> arrayValue(depth)
            '"' -> string()
            't' -> literal("true", true)
            'f' -> literal("false", false)
            'n' -> literal("null", null)
            else -> if (char == '-' || char in '0'..'9') number() else throw IllegalArgumentException()
        }
    }

    private fun objectValue(depth: Int): Map<String, Any?> {
        at++
        val fields = LinkedHashMap<String, Any?>()
        space()
        if (peek() == '}') {
            at++
            return fields
        }
        while (true) {
            space()
            require(peek() == '"')
            val key = string()
            require(fields.size < 16 && !fields.containsKey(key))
            space()
            require(peek() == ':')
            at++
            fields[key] = value(depth + 1)
            space()
            when (peek()) {
                ',' -> at++
                '}' -> {
                    at++
                    return fields
                }
                else -> throw IllegalArgumentException()
            }
        }
    }

    private fun arrayValue(depth: Int): List<Any?> {
        at++
        val items = ArrayList<Any?>()
        space()
        if (peek() == ']') {
            at++
            return items
        }
        while (true) {
            items.add(value(depth + 1))
            require(items.size <= PHRASE_ARCHIVE_ITEMS + 1)
            space()
            when (peek()) {
                ',' -> at++
                ']' -> {
                    at++
                    return items
                }
                else -> throw IllegalArgumentException()
            }
        }
    }

    private fun string(): String {
        at++
        val out = StringBuilder()
        while (true) {
            require(at < text.length)
            val char = text[at++]
            when {
                char == '"' -> return out.toString()
                char == '\\' -> {
                    require(at < text.length)
                    when (val escape = text[at++]) {
                        '"', '\\', '/' -> out.append(escape)
                        'b' -> out.append('\b')
                        'f' -> out.append('\u000C')
                        'n' -> out.append('\n')
                        'r' -> out.append('\r')
                        't' -> out.append('\t')
                        'u' -> {
                            require(at + 4 <= text.length)
                            val code = text.substring(at, at + 4).toIntOrNull(16) ?: throw IllegalArgumentException()
                            at += 4
                            out.append(code.toChar())
                        }
                        else -> throw IllegalArgumentException()
                    }
                }
                char < ' ' -> throw IllegalArgumentException()
                else -> out.append(char)
            }
            require(out.length <= 1024)
        }
    }

    private fun number(): Double {
        val start = at
        if (peek() == '-') at++
        while (at < text.length && (text[at] in '0'..'9' || text[at] in ".eE+-")) at++
        require(at > start)
        return text.substring(start, at).toDoubleOrNull() ?: throw IllegalArgumentException()
    }

    private fun literal(word: String, value: Any?): Any? {
        require(text.startsWith(word, at))
        at += word.length
        return value
    }

    private fun peek(): Char {
        require(at < text.length)
        return text[at]
    }
}
