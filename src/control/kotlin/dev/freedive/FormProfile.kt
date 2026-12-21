package dev.freedive

import android.content.Context
import androidx.core.content.edit

internal enum class ProfileField(val key: String, val title: Int) {
    NAME("name", R.string.profile_name),
    EMAIL("email", R.string.profile_email),
    PHONE("phone", R.string.profile_phone),
    ADDRESS1("address1", R.string.profile_address1),
    ADDRESS2("address2", R.string.profile_address2),
    CITY("city", R.string.profile_city),
    POSTCODE("postcode", R.string.profile_postcode),
    COUNTRY("country", R.string.profile_country);

    val placeholder get() = "{$key}"
}

internal sealed interface ProfileFill {
    data class Value(val field: ProfileField, val text: String) : ProfileFill
    data class Empty(val field: ProfileField) : ProfileFill
    data class Unknown(val key: String) : ProfileFill
    data object Mixed : ProfileFill
}

private val placeholder = Regex("""\{([a-z][a-z0-9_]{0,23})\}""", RegexOption.IGNORE_CASE)
private val cardNumber = Regex("""\p{N}(?:[ -]?\p{N}){12,18}""")
private val longNumber = Regex("""\p{N}{9,}""")
private const val EDGE = """[\p{L}\p{M}\p{N}]"""

// Contact details stay on the phone. The model sees only placeholder names.
internal class FormProfile(values: Map<ProfileField, String>) {
    private val values = values.filter { (field, value) -> value.isNotEmpty() && accepts(field, value) }
    private val patterns = this.values.entries.sortedByDescending { it.value.length }.map { (field, value) ->
        Regex("(?<!$EDGE)" + Regex.escape(value) + "(?!$EDGE)", RegexOption.IGNORE_CASE) to field.placeholder
    }

    val inUse get() = values.isNotEmpty()
    val placeholders get() = ProfileField.entries.filter { it in values }.map { it.placeholder }

    operator fun get(field: ProfileField) = values[field].orEmpty()

    fun fill(text: String): ProfileFill? {
        val found = placeholder.findAll(text).toList()
        if (found.isEmpty()) return null
        val match = found.singleOrNull()?.takeIf { it.value == text } ?: return ProfileFill.Mixed
        val key = match.groupValues[1].lowercase()
        val field = ProfileField.entries.singleOrNull { it.key == key } ?: return ProfileFill.Unknown(key)
        return values[field]?.let { ProfileFill.Value(field, it) } ?: ProfileFill.Empty(field)
    }

    fun redact(text: String) = patterns.fold(text) { result, (pattern, name) ->
        pattern.replace(result, Regex.escapeReplacement(name))
    }

    fun appearsIn(text: String) = patterns.any { it.first.containsMatchIn(text) }

    companion object {
        private const val PREFS = "form_profile"

        @Volatile var current = FormProfile(emptyMap())
            private set

        // Card, bank and ID numbers are never stored, even in the wrong field.
        fun accepts(field: ProfileField, value: String): Boolean {
            if (value.isEmpty()) return true
            if (!value.isVisibleValue(MAX_ENTRY) || value != value.trim() || placeholder.containsMatchIn(value)) return false
            return if (field == ProfileField.PHONE) value.count(Char::isDigit) <= 15
            else !cardNumber.containsMatchIn(value) && !longNumber.containsMatchIn(value)
        }

        fun load(context: Context): FormProfile {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return FormProfile(ProfileField.entries.associateWith { prefs.getString(it.key, null).orEmpty() })
                .also { current = it }
        }

        fun save(context: Context, values: Map<ProfileField, String>): Boolean {
            if (values.any { (field, value) -> !accepts(field, value) }) return false
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit(commit = true) {
                clear()
                values.filterValues { it.isNotEmpty() }.forEach { (field, value) -> putString(field.key, value) }
            }
            load(context)
            return true
        }

        fun clear(context: Context) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit(commit = true) { clear() }
            current = FormProfile(emptyMap())
        }
    }
}

internal val AgentScreen.imageSafe get() = source.visionSafe && items.none { FormProfile.current.appearsIn(it.label) }
