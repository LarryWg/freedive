package dev.freedive

import android.app.SearchManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.net.toUri

// Launcher labels are data. The command grammar used for manual shortcuts does not apply to them.
internal fun Context.agentDirectory() = AppDirectory(this) { label, pkg ->
    controlApp(pkg, packageName) && label == label.trim() && label.isVisibleValue(80) && safeReplyText(label)
}

internal fun List<LaunchableApp>.uniqueApp(label: String) = singleOrNull { it.label.equals(label, true) }

internal class AgentLaunch(
    val label: String,
    val packageName: String,
    val decision: Decision,
    private val intent: Intent,
    val app: LaunchableApp? = null,
    val systemPage: Boolean = false,
    private val handler: AndroidHandler? = null,
    private val resolvedRole: Boolean = false
) {
    val nativeSearch get() = intent.action == Intent.ACTION_SEARCH

    private fun sameHandler(context: Context, installed: List<LaunchableApp>): Boolean {
        val current = context.defaultLaunch(handler ?: return true, installed, "") ?: return false
        return intent.filterEquals(current.intent) && (!resolvedRole || current.resolvedRole)
    }

    // Revalidate the installed component, even when opening an app's search activity.
    fun checkedIntent(context: Context): Intent? = try {
        val installed = if (app == null) emptyList() else context.agentDirectory().entries()
        if (app != null && installed.uniqueApp(app.label) != app) null
        else if (!sameHandler(context, installed)) null
        else intent.takeIf {
            val info = context.packageManager.resolveActivity(it, 0)?.activityInfo
            info != null && info.enabled && info.exported && info.permission.isNullOrEmpty() &&
                info.packageName == packageName && it.component == ComponentName(info.packageName, info.name)
        }?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    } catch (_: RuntimeException) {
        null
    }
}

internal fun Context.settingsIntent(action: String): Intent? {
    if (action.isBlank()) return null
    val intent = Intent(action)
    val flags = PackageManager.MATCH_DEFAULT_ONLY or PackageManager.MATCH_SYSTEM_ONLY
    val info = packageManager.resolveActivity(intent, flags)?.activityInfo ?: return null
    if (!info.exported || !info.enabled || info.packageName == "android" || !info.permission.isNullOrEmpty()) return null
    // NEW_TASK alone can restore a different page on top of the requested one.
    return intent.setClassName(info.packageName, info.name).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
}

private fun Context.systemLaunch(goal: String, page: SettingsPage): AgentLaunch? {
    val intent = settingsIntent(page.action) ?: return null
    val name = getString(page.label)
    val named = goal.supplies(name) || goal.supplies(page.tool.replace('_', ' '))
    return AgentLaunch(name, checkNotNull(intent.component).packageName, if (named) Decision.DIRECT else Decision.REVIEW,
        intent, systemPage = true)
}

internal fun Context.agentLaunch(
    goal: String, action: AgentAction.Launch, apps: List<LaunchableApp>, searchDecision: Decision?,
    goalOnly: Boolean = false
): AgentLaunch? {
    val intent: Intent
    val decision: Decision
    val label: String
    var app: LaunchableApp? = null
    when (action) {
        is AgentAction.Settings -> return systemLaunch(goal, action.page)
        is AgentAction.Open -> {
            val page = SettingsPage.GENERAL
            if (action.app.equals(getString(page.label), true) || action.app.equals(page.tool, true)) {
                return systemLaunch(goal, page)
            }
            app = apps.uniqueApp(action.app) ?: return null
            label = app.label
            intent = Intent.makeMainActivity(ComponentName(app.packageName, app.className))
            decision = if (goal.supplies(label)) Decision.DIRECT else Decision.REVIEW
        }
        is AgentAction.AppSearch -> {
            app = apps.uniqueApp(action.app) ?: return null
            if (!goal.supplies(app.label) || !goal.supplies(action.query) || privateControl(action.query)) return null
            label = app.label
            val search = Intent(Intent.ACTION_SEARCH).setPackage(app.packageName)
                .putExtra(SearchManager.QUERY, action.query)
            val handler = packageManager.resolveActivity(search, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo
            intent = if (handler?.packageName == app.packageName && handler.exported &&
                handler.enabled && handler.permission.isNullOrEmpty()) {
                search.setClassName(handler.packageName, handler.name)
            } else Intent.makeMainActivity(ComponentName(app.packageName, app.className))
            decision = Decision.DIRECT
        }
        is AgentAction.Search -> {
            decision = searchDecision?.takeIf { it == Decision.DIRECT || it == Decision.REVIEW } ?: return null
            label = action.request.site.label
            intent = if (action.browser) {
                val handler = Intent(Intent.ACTION_VIEW, "https://".toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
                    .resolveActivity(packageManager) ?: return null
                if (!controlApp(handler.packageName, packageName)) return null
                action.request.browserIntent().setPackage(handler.packageName)
            } else action.request.intent(this)
        }
        is AgentAction.DefaultApp -> return defaultLaunch(action.handler, apps, goal,
            verifyRoleName = action.launchOnly && goalOnly)
    }
    val component = intent.resolveActivity(packageManager) ?: return null
    if (!controlApp(component.packageName, packageName) || app != null && component.packageName != app.packageName) return null
    intent.component = component
    return AgentLaunch(label, component.packageName, decision, intent, app)
}
