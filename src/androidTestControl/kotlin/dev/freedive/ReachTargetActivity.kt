package dev.freedive

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

// A toolbar at the top of a separate app. The status shows which control received a click.
// It runs in the test APK, which has no Kotlin runtime.
class ReachTargetActivity : Activity() {
    private var sort: Button? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val status = TextView(this).apply {
            text = "Ready"
            gravity = Gravity.CENTER
        }
        val menu = Button(this).apply {
            text = "Menu"
            isAllCaps = false
            setOnClickListener { status.text = "Menu opened" }
        }
        val sort = Button(this).apply {
            text = "Sort"
            isAllCaps = false
            setOnClickListener { status.text = if (TextUtils.equals(text, "Sort")) "Sorted" else "Filtered" }
        }
        this.sort = sort
        val bar = LinearLayout(this).apply {
            addView(menu, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(sort, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            addView(bar)
            addView(status, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        })
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        intent?.getStringExtra("label")?.let { sort?.text = it }
    }
}
