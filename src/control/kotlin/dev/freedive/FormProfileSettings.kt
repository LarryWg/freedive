package dev.freedive

import android.app.Activity
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.TextView

class FormProfileSettings : Activity() {
    private val ui by lazy { ControlViews(this) }
    private val fields = linkedMapOf<ProfileField, EditText>()
    private lateinit var status: TextView

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        preparePipWindow()
        val saved = FormProfile.load(this)
        with(ui) {
            setContentView(page {
                header(R.string.profile_title) { finish() }
                line(label(R.string.profile_intro, 15), 16)
                for (entry in ProfileField.entries) {
                    val input = field(entry.title, View.generateViewId()).apply {
                        inputType = entry.inputType or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                        filters = arrayOf(InputFilter.LengthFilter(MAX_ENTRY))
                        setText(saved[entry])
                    }
                    line(label(entry.title, 14).apply { labelFor = input.id }, 14)
                    line(input, 6)
                    fields[entry] = input
                }
                status = label(0, 14).apply {
                    id = R.id.profile_status
                    accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                }
                line(status, 14)
                row(
                    button(R.string.profile_clear, R.id.profile_clear).apply { setOnClickListener { clear() } },
                    button(R.string.profile_save, R.id.profile_save, primaryText).apply { setOnClickListener { save() } },
                    gap = 12
                )
            })
        }
    }

    private fun save() {
        val values = fields.mapValues { it.value.text.toString().trim() }
        val rejected = values.entries.firstOrNull { (field, value) -> !FormProfile.accepts(field, value) }
        if (rejected != null || !FormProfile.save(this, values)) {
            val field = rejected?.key ?: ProfileField.NAME
            show(getString(R.string.profile_invalid, getString(field.title)), error = true)
            fields.getValue(field).requestFocus()
            return
        }
        show(getString(R.string.profile_saved))
    }

    private fun clear() {
        FormProfile.clear(this)
        fields.values.forEach { it.setText("") }
        show(getString(R.string.profile_cleared))
    }

    private fun show(message: String, error: Boolean = false) {
        status.text = message
        status.setTextColor(if (error) ui.rose else ui.muted)
    }
}

private val ProfileField.inputType get() = when (this) {
    ProfileField.NAME -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PERSON_NAME or
        InputType.TYPE_TEXT_FLAG_CAP_WORDS
    ProfileField.EMAIL -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
    ProfileField.PHONE -> InputType.TYPE_CLASS_PHONE
    ProfileField.ADDRESS1, ProfileField.ADDRESS2 -> InputType.TYPE_CLASS_TEXT or
        InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS or InputType.TYPE_TEXT_FLAG_CAP_WORDS
    ProfileField.POSTCODE -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
    ProfileField.CITY, ProfileField.COUNTRY -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
}
