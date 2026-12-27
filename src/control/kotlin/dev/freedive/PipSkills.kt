package dev.freedive

import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.Toast

class PipSkills : PipSettingsPage() {
    private val ui by lazy { ControlViews(this) }
    private val library by lazy { PipLibrary(this) }
    private var draft: (() -> PipSkill)? = null
    private val skillId get() = intent.getStringExtra("skill")
    private val lesson get() = intent.getBooleanExtra("lesson", false)
    private val routeApp get() = intent.getStringExtra("routes")

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        skillId?.let { id ->
            val skill = when {
                lesson -> suggestion()
                id.isEmpty() -> PipSkill("", "")
                else -> library.skills.find { it.id == id }
            }
            if (skill == null) finish() else editor(skill)
        }
    }

    override fun onResume() {
        super.onResume()
        if (skillId == null) {
            val app = routeApp
            if (app != null) review(app) else index()
        }
    }

    // Avoid putting unfinished notes into Android's saved state.
    override fun onRetainNonConfigurationInstance(): Any? = draft?.invoke()

    private fun confirm(action: Int, prompt: String, change: () -> Unit) {
        AlertDialog.Builder(this).setMessage(prompt).setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(action) { _, _ -> change() }.show()
    }

    private fun edit(id: String = "", suggestion: Boolean = false) {
        startActivity(Intent(this, PipSkills::class.java).putExtra("skill", id).putExtra("lesson", suggestion))
    }

    private fun suggestion(): PipSkill? {
        val steps = library.draft
        if (steps.isEmpty()) return null
        val notes = buildString {
            for (step in steps) {
                val text = getString(R.string.skill_step, step.control.idWords(), step.destination)
                if (length + text.length + 1 > 800) break
                if (isNotEmpty()) append('\n')
                append(text)
            }
        }
        return PipSkill("", notes)
    }

    private fun lessonButton(model: ModelSession?) = with(ui) {
        val pending = library.draft.isNotEmpty()
        val armed = model != null && PipLibrary.teaching(model)
        val name = when {
            pending -> R.string.skill_review
            armed -> R.string.skill_teach_cancel
            else -> R.string.skill_teach
        }
        button(name, R.id.skill_teach, card).apply {
            setTextColor(if (armed) rose else mint)
            setOnClickListener {
                when {
                    pending -> edit(suggestion = true)
                    model != null && armed -> {
                        PipLibrary.teach(model, false)
                        index()
                    }
                    model == null || !agentScreenAccess || !quickNavigation || classicPlanner ||
                        ChatTasks.privateMode || agentLive || earlyPlanning -> {
                        AlertDialog.Builder(context).setMessage(R.string.skill_teach_setup)
                            .setPositiveButton(android.R.string.ok, null).show()
                    }
                    else -> confirm(R.string.skill_teach_start, getString(R.string.skill_teach_intro)) {
                        PipLibrary.teach(model, true)
                        index()
                    }
                }
            }
        }
    }

    private fun index(): Unit = with(ui) {
        val skills = library.skills
        val routes = library.routes.groupBy { it.app }.toMutableMap()
        for (app in library.pausedApps) routes.putIfAbsent(app, emptyList())
        val model = ModelSession.current
        setContentView(page {
            header(R.string.pip_skills) { finish() }
            line(hero(), 18)
            line(lessonButton(model), 12)
            if (skills.isNotEmpty()) {
                section(R.string.skill_mine)
                line(group(skills.map { skill ->
                    val enabled = toggle(skill.enabled, getString(R.string.skill_enabled, skill.title)) { value ->
                        library.replace(library.skills.map { if (it.id == skill.id) it.copy(enabled = value) else it })
                    }
                    item(skill.title, skill.steps, enabled, { edit(skill.id) })
                }))
            }
            section(R.string.skill_memory)
            val learn = toggle(library.learning, getString(R.string.skill_learn)) { library.learning = it }
                .apply { id = R.id.skill_learn }
            val share = if (model != null && model.access != ScreenAccess.GOAL) {
                val view = toggle(PipLibrary.sharedWith(model), getString(R.string.skill_share)) {
                    library.share(model, it)
                }.apply { id = R.id.skill_share }
                item(getString(R.string.skill_share), getString(R.string.skill_share_detail, model.recipient(context)),
                    view, { view.toggle() })
            } else {
                item(getString(R.string.skill_share), getString(R.string.skill_connect), arrow(), {
                    startActivity(Intent(context, ScreenSharing::class.java))
                })
            }
            line(group(listOf(item(getString(R.string.skill_learn), getString(R.string.skill_learn_detail),
                learn, { learn.toggle() }), share)))
            section(R.string.skill_routes)
            line(label(R.string.skill_routes_detail, 14), 7)
            if (routes.isNotEmpty()) {
                line(group(routes.map { (app, steps) ->
                    val current = version(app)
                    val count = steps.count { it.confirmed && it.version == current }
                    val detail = if (app in library.pausedApps) getString(R.string.skill_route_paused)
                        else getString(R.string.skill_route_progress, count, steps.size - count)
                    item(appName(app), detail, arrow(), {
                        startActivity(Intent(context, PipSkills::class.java).putExtra("routes", app))
                    })
                }), 12)
            }
            if (routes.isNotEmpty() || skills.isNotEmpty() || library.draft.isNotEmpty()) {
                line(button(R.string.skill_clear, color = Color.TRANSPARENT).apply {
                    setTextColor(rose)
                    setOnClickListener {
                        confirm(R.string.skill_clear, getString(R.string.skill_clear_question)) {
                            library.clear()
                            index()
                        }
                    }
                }, 16)
            }
        })
    }

    private fun hero() = with(ui) {
        column().apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, if (dark)
                intArrayOf(0xff423863.toInt(), 0xff31385b.toInt())
            else intArrayOf(0xffefe8ff.toInt(), 0xffdfeeff.toInt())).apply { cornerRadius = dp(26).toFloat() }
            setPadding(dp(20), dp(18), dp(18), dp(16))
            val intro = LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                val copy = column().apply {
                    line(title(R.string.skill_hero, 21), 0)
                    line(label(R.string.skill_hero_detail, 14), 6)
                }
                addView(copy, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                if (!compact) addView(ImageView(context).apply {
                    setImageResource(R.drawable.pip_thinking)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, dp(90), dp(90))
            }
            line(intro, 0)
            line(button(R.string.skill_create, R.id.skill_create, mint).apply {
                setOnClickListener { edit() }
            }, 14)
        }
    }

    private fun toggle(value: Boolean, name: String, change: (Boolean) -> Unit): CompoundButton = Switch(this).apply {
        minHeight = ui.dp(48)
        minWidth = ui.dp(48)
        contentDescription = name
        filterTouchesWhenObscured = true
        isSaveEnabled = false
        isChecked = value
        setOnCheckedChangeListener { _, enabled -> change(enabled) }
    }

    private fun arrow() = ImageView(this).apply {
        setImageDrawable(ui.icon(R.drawable.model_next, ui.muted))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun group(items: List<View>) = with(ui) {
        column().apply {
            background = shape(card, 22)
            clipToOutline = true
            items.forEachIndexed { index, row ->
                if (index > 0) addView(View(context).apply { setBackgroundColor(stroke) },
                    LinearLayout.LayoutParams(MATCH_PARENT, 1).apply { marginStart = dp(16) })
                line(row, 0)
            }
        }
    }

    private fun item(name: String, detail: String, trailing: View? = null, click: (() -> Unit)? = null) = with(ui) {
        LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            if (click != null) {
                background = ripple(card, 0)
                filterTouchesWhenObscured = true
                setOnClickListener { click() }
            }
            val copy = column().apply {
                line(label(size = 16, color = primaryText).apply {
                    text = name
                    typeface = strong
                }, 0)
                line(label(size = 14).apply {
                    text = detail
                    if (trailing is CompoundButton && trailing.id == View.NO_ID) {
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                    }
                }, 4)
            }
            setPadding(dp(16), dp(14), dp(16), dp(14))
            addView(copy, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                if (trailing != null) marginEnd = dp(13)
            })
            if (trailing != null) addView(trailing)
        }
    }

    private fun editor(skill: PipSkill) = with(ui) {
        val existing = !skillId.isNullOrEmpty()
        val copy = (lastNonConfigurationInstance as? PipSkill) ?: skill
        val name = field(R.string.skill_name_hint, R.id.skill_title).apply {
            filters = arrayOf(InputFilter.LengthFilter(72))
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_ACTION_NEXT
            setText(copy.title)
        }
        val notes = field(R.string.skill_steps_hint, R.id.skill_notes).apply {
            filters = arrayOf(InputFilter.LengthFilter(800))
            isSingleLine = false
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            gravity = Gravity.TOP or Gravity.START
            minLines = 6
            setText(copy.steps)
        }
        draft = { skill.copy(title = name.text.toString(), steps = notes.text.toString()) }
        setContentView(page {
            val heading = when {
                existing -> R.string.skill_edit
                lesson -> R.string.skill_review
                else -> R.string.skill_create
            }
            header(heading) { finish() }
            line(label(if (lesson) R.string.skill_review_help else R.string.skill_edit_help, 15), 20)
            section(R.string.skill_title)
            line(name)
            section(R.string.skill_notes)
            line(notes)
            line(label(R.string.skill_private, 14), 12)
            line(button(R.string.skill_save, R.id.skill_save, mint).apply {
                setOnClickListener { save(skill, name, notes) }
            }, 20)
            if (lesson) line(button(R.string.skill_discard, color = Color.TRANSPARENT).apply {
                setTextColor(rose)
                setOnClickListener {
                    confirm(R.string.skill_discard, getString(R.string.skill_discard_question)) {
                        library.discard()
                        finish()
                    }
                }
            })
            if (existing) line(button(R.string.skill_delete, color = Color.TRANSPARENT).apply {
                setTextColor(rose)
                setOnClickListener {
                    confirm(R.string.skill_delete, getString(R.string.skill_delete_question, skill.title)) {
                        library.replace(library.skills.filterNot { it.id == skill.id })
                        finish()
                    }
                }
            })
        })
    }

    private fun save(skill: PipSkill, name: EditText, notes: EditText) {
        val next = skill.copy(title = name.text.toString().trim(), steps = notes.text.toString().trim())
        val others = library.skills.filterNot { it.id == next.id }
        when {
            !next.valid() -> Toast.makeText(this, R.string.skill_invalid, Toast.LENGTH_LONG).show()
            others.any { it.title.equals(next.title, true) } -> name.error = getString(R.string.skill_duplicate)
            else -> {
                library.replace(listOf(next) + others, reviewed = lesson)
                finish()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun version(app: String) = try {
        packageManager.getPackageInfo(app, 0).lastUpdateTime
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    @Suppress("DEPRECATION")
    private fun appName(app: String) = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(app, 0)).toString()
    } catch (_: PackageManager.NameNotFoundException) {
        app
    }

    private fun review(app: String) = with(ui) {
        val routes = library.routes.filter { it.app == app }
        val current = version(app)
        val name = appName(app)
        val use = toggle(app !in library.pausedApps, getString(R.string.skill_route_use)) { enabled ->
            library.allowRoutes(app, enabled)
        }
        setContentView(page {
            header(R.string.skill_routes) { finish() }
            line(label(R.string.skill_routes_detail, 15), 16)
            line(item(name, getString(R.string.skill_route_use), use, { use.toggle() }), 20)
            line(group(routes.asReversed().map { step ->
                val state = if (step.confirmed) R.string.skill_route_confirmed else R.string.skill_route_under_review
                val detail = if (step.version != current) getString(R.string.skill_route_old) else
                    getString(R.string.skill_route_details, getString(state), step.successes, step.misses)
                item(getString(R.string.skill_route_open, step.control.idWords(), step.destination), detail)
            }))
            if (routes.isNotEmpty()) line(button(R.string.skill_route_forget, color = Color.TRANSPARENT).apply {
                setTextColor(rose)
                setOnClickListener {
                    confirm(R.string.skill_route_forget, getString(R.string.skill_route_forget_question, name)) {
                        library.forgetRoutes(app)
                        finish()
                    }
                }
            }, 20)
        })
    }
}
