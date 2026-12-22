package dev.freedive

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView

// Two pages that swap on every tap, or a long list that can hand focus to another app at one row.
// The test APK has no Kotlin library.
class ProgressTargetActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val height = (56 * resources.displayMetrics.density).toInt()
        if (intent.hasExtra("rows")) {
            val count = intent.getIntExtra("rows", 0).takeIf { it > 0 } ?: 100_000
            val leaveAt = intent.getIntExtra("leaveAt", 0)
            // Jump a page at once so every observation is of a settled list.
            setContentView(object : ListView(this) {
                override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
                    val page = height - paddingTop - paddingBottom
                    val step = when (action) {
                        AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> if (canScrollList(1)) page else 0
                        AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> if (canScrollList(-1)) -page else 0
                        else -> return super.performAccessibilityAction(action, arguments)
                    }
                    if (step == 0) return false
                    scrollListBy(step)
                    return true
                }
            }.apply {
                fitsSystemWindows = true
                adapter = object : BaseAdapter() {
                    private var left = false
                    override fun getCount() = count
                    override fun getItem(position: Int) = position
                    override fun getItemId(position: Int) = position.toLong()
                    override fun getView(position: Int, old: View?, parent: ViewGroup?): View {
                        if (position + 1 == leaveAt && !left) {
                            left = true
                            parent?.post { startActivity(Intent(this@ProgressTargetActivity, GestureTargetActivity::class.java)) }
                        }
                        return ((old as? TextView) ?: TextView(this@ProgressTargetActivity).apply {
                            gravity = Gravity.CENTER_VERTICAL
                            minHeight = height
                        }).apply { text = "Row ${position + 1}" }
                    }
                }
            })
            return
        }
        val page = TextView(this).apply { text = "Page A" }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            gravity = Gravity.CENTER
        }
        layout.addView(page, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, height))
        for (name in arrayOf("Next", "Previous", "More")) {
            layout.addView(TextView(this).apply {
                text = name
                gravity = Gravity.CENTER
                setOnClickListener { page.text = if ("Page A".equals(page.text)) "Page B" else "Page A" }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height))
        }
        setContentView(layout)
    }
}
