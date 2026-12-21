package dev.freedive

import android.app.Activity
import android.os.Bundle
import android.text.InputType
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

// A delivery form in the test APK, separate from the accessibility service.
class FormFixtureActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            isFocusableInTouchMode = true
            requestFocus()
        }
        fun field(name: String, viewId: Int, type: Int) = EditText(this).apply {
            id = viewId
            hint = name
            isSingleLine = true
            inputType = type
            root.addView(this, MATCH_PARENT, WRAP_CONTENT)
        }
        root.addView(TextView(this).apply { text = "Delivery details" }, MATCH_PARENT, WRAP_CONTENT)
        field("Full name", android.R.id.text1, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PERSON_NAME)
        field("Email", android.R.id.text2, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        field("City", android.R.id.input, InputType.TYPE_CLASS_TEXT)
        field("Search", android.R.id.message, InputType.TYPE_CLASS_TEXT)
        root.addView(Button(this).apply { text = "Continue" }, MATCH_PARENT, WRAP_CONTENT)
        setContentView(root)
    }
}
