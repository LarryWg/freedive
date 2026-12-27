package dev.freedive

import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.View
import android.widget.CheckedTextView
import android.widget.LinearLayout
import androidx.core.graphics.drawable.toBitmap
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged

class BlockedApps : PipSettingsPage() {
    private val ui by lazy { ControlViews(this) }
    private data class App(val pkg: String, val name: String, val icon: Drawable?)

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        with(ui) {
            val search = field(R.string.pip_app_filter, R.id.pip_app_filter).apply {
                setCompoundDrawablesRelativeWithIntrinsicBounds(icon(R.drawable.chat_search, muted), null, null, null)
                compoundDrawablePadding = dp(10)
            }
            val status = label(R.string.pip_apps_loading, 15).apply {
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
            val list = column().apply {
                id = R.id.pip_app_list
                background = shape(card, 22)
                clipToOutline = true
                dividerDrawable = shape(stroke, 0).apply { setSize(-1, 1) }
                dividerPadding = dp(16)
                showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
            }
            setContentView(page {
                header(R.string.pip_blocked_apps) { finish() }
                line(label(R.string.pip_blocked_hint), 18)
                line(search, 16)
                line(status, 14)
                line(list, 14)
            })
            val size = dp(32)
            Thread {
                val apps = loadApps(size)
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    val names = apps.groupingBy { it.name.trim().lowercase() }.eachCount()
                    val rows = apps.map { app ->
                        val duplicate = names.getValue(app.name.trim().lowercase()) > 1
                        app to appRow(list, app, duplicate).also { list.line(it, 0) }
                    }
                    fun filter() {
                        val query = search.text.toString().trim()
                        for ((app, row) in rows) {
                            row.isVisible = app.name.contains(query, true) || app.pkg.contains(query, true)
                        }
                        list.isVisible = rows.any { it.second.isVisible }
                        status.isVisible = !list.isVisible
                    }
                    status.setText(if (apps.isEmpty()) R.string.pip_apps_empty else R.string.pip_apps_no_match)
                    search.doAfterTextChanged { filter() }
                    filter()
                }
            }.start()
        }
    }

    private fun loadApps(size: Int): List<App> {
        val blocked = blockedApps
        val installed = AppDirectory(applicationContext) { label, pkg ->
            controlApp(pkg, packageName) && label.isVisibleValue(80)
        }.entries().distinctBy { it.packageName }
        val apps = installed.map { app ->
            val icon = try {
                packageManager.getApplicationIcon(app.packageName).toBitmap(size, size).toDrawable(resources)
            } catch (_: PackageManager.NameNotFoundException) {
                null
            } catch (_: RuntimeException) {
                null
            }
            App(app.packageName, app.label, icon)
        }
        // Keep saved exclusions editable even when an app has been removed.
        val missing = (blocked - apps.map { it.pkg }.toSet()).map { App(it, it, null) }
        return (apps + missing).sortedByDescending { it.pkg in blocked }
    }

    private fun appRow(parent: LinearLayout, app: App, duplicate: Boolean) = with(ui) {
        val view = layoutInflater.inflate(android.R.layout.simple_list_item_multiple_choice, parent, false)
        (view as CheckedTextView).apply {
            id = View.NO_ID
            background = ripple(card, 0)
            minHeight = dp(60)
            setPaddingRelative(dp(16), dp(10), dp(16), dp(10))
            typeface = font
            textSize = 16f
            setTextColor(primaryText)
            text = if (duplicate) itemText(app.name, app.pkg) else app.name
            val image = app.icon ?: icon(R.drawable.model_device, muted)
            image.setBounds(0, 0, dp(32), dp(32))
            setCompoundDrawablesRelative(image, null, null, null)
            compoundDrawablePadding = dp(12)
            isFocusable = true
            filterTouchesWhenObscured = true
            isSaveEnabled = false
            fun refresh() {
                isChecked = !pipAllows(app.pkg)
                stateDescription = getString(if (isChecked) R.string.pip_app_blocked else R.string.pip_app_allowed)
            }
            refresh()
            setOnClickListener {
                setAppBlocked(app.pkg, !isChecked)
                refresh()
            }
        }
    }
}
