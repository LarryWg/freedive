package dev.freedive

import android.app.Activity
import android.app.AlertDialog
import android.content.res.ColorStateList
import android.text.InputFilter
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.isVisible

// The Child mode tab of the Control screen.
internal class ChildSetup(private val host: Activity, private val ui: ControlViews) {
    private val boxes = mutableListOf<CheckBox>()
    private val list = ui.column()
    private val phone: RadioButton
    private val cloud: RadioButton
    private val models: RadioGroup
    private val screen: Switch
    private val pin: EditText
    private val again: EditText
    private val limits: RadioGroup
    private val form: LinearLayout
    private val running: TextView
    private var agreed: String? = null
    private var loading = false
    val view: LinearLayout

    init {
        with(ui) {
            phone = choice(R.string.child_model_phone, R.id.child_model_phone).apply { available(false) }
            cloud = choice(R.string.child_model_cloud, R.id.child_model_cloud)
            screen = Switch(host).apply {
                id = R.id.child_screen
                text = itemText(R.string.child_screen, host.getString(R.string.child_screen_detail))
                typeface = font
                textSize = 16f
                setTextColor(primaryText)
                minHeight = dp(56)
                isEnabled = false
                isSaveEnabled = false
                filterTouchesWhenObscured = true
            }
            models = RadioGroup(host).apply {
                addView(choice(R.string.child_model_none, R.id.child_model_none))
                addView(phone)
                addView(cloud)
                check(R.id.child_model_none)
                setOnCheckedChangeListener { _, checked ->
                    if (checked == R.id.child_model_cloud && agreed != ModelSession.current?.config?.childTag) agree()
                    screen.isEnabled = checked != R.id.child_model_none
                    if (!screen.isEnabled) screen.isChecked = false
                }
            }
            pin = pinField(R.string.child_pin_hint, R.id.child_pin)
            again = pinField(R.string.child_pin_again, R.id.child_pin_again)
            limits = RadioGroup(host).apply {
                for (minutes in listOf(15, 30, 60, 0)) addView(choice(0, View.generateViewId()).apply {
                    tag = minutes
                    text = if (minutes == 0) host.getString(R.string.child_no_limit)
                        else host.resources.getQuantityString(R.plurals.child_minutes, minutes, minutes)
                    if (minutes == 30) isChecked = true
                })
            }
            list.line(label(R.string.child_loading), 0)
            form = column().apply {
                line(label(R.string.child_intro), 0)
                section(R.string.child_apps)
                line(list, 4)
                section(R.string.child_model)
                line(label(R.string.child_model_detail), 4)
                line(models, 4)
                line(screen, 8)
                section(R.string.child_pin)
                line(pin, 8)
                line(again, 8)
                section(R.string.child_time)
                line(limits, 4)
                section(R.string.child_limits)
                line(label(R.string.child_limits_detail), 4)
                line(button(R.string.child_start, R.id.child_start, primaryText).apply {
                    setOnClickListener { start() }
                }, 24)
            }
            running = label(R.string.child_running, color = primaryText).apply { id = R.id.child_running }
            view = column().apply {
                line(running, 0)
                line(form, 0)
            }
        }
    }

    fun show() {
        // A running session can only end with the PIN.
        val active = ChildPrefs(host).active
        running.isVisible = active
        form.isVisible = !active
        val config = ModelSession.current?.config
        val ready = config != null && !config.phone && config.isValid && !config.isRealtime
        cloud.isVisible = ready
        if (ready) cloud.text = host.getString(R.string.child_model_cloud_named, cloudName())
        if (models.checkedRadioButtonId == R.id.child_model_cloud && (!ready || agreed != config?.childTag)) {
            models.check(R.id.child_model_none)
        }
        if (loading || boxes.isNotEmpty()) return
        loading = true
        Thread {
            val apps = host.agentDirectory().entries()
            val phoneReady = phoneModelSetup() == PhoneSetup.READY
            host.runOnUiThread { if (!host.isDestroyed) fill(apps, phoneReady) }
        }.start()
    }

    private fun cloudName() = ModelSession.current?.config?.let {
        host.getString(it.provider.title) + " (" + it.model + ")"
    }.orEmpty()

    private fun ControlViews.choice(title: Int, viewId: Int) = RadioButton(host).apply {
        id = viewId
        if (title != 0) setText(title)
        typeface = font
        textSize = 16f
        setTextColor(primaryText)
        buttonTintList = ColorStateList.valueOf(mint)
        minHeight = dp(48)
        isSaveEnabled = false
        filterTouchesWhenObscured = true
    }

    private fun RadioButton.available(ready: Boolean) {
        isEnabled = ready
        alpha = if (ready) 1f else 0.5f
        setTextColor(if (ready) ui.primaryText else ui.muted)
        buttonTintList = ColorStateList.valueOf(if (ready) ui.mint else ui.muted)
    }

    private fun ControlViews.pinField(hint: Int, viewId: Int) = field(hint, viewId).apply {
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        typeface = font
        filters = arrayOf(InputFilter.LengthFilter(6))
    }

    private fun fill(apps: List<LaunchableApp>, phoneReady: Boolean) = with(ui) {
        list.removeAllViews()
        if (apps.isEmpty()) list.line(label(R.string.child_no_apps), 0)
        for (app in apps) {
            val box = CheckBox(host).apply {
                text = app.label
                tag = app.packageName
                typeface = font
                textSize = 16f
                setTextColor(primaryText)
                buttonTintList = ColorStateList.valueOf(mint)
                minHeight = dp(48)
                isSaveEnabled = false
                filterTouchesWhenObscured = true
            }
            boxes += box
            list.line(box, 0)
        }
        phone.available(phoneReady)
        if (!phoneReady) phone.text = host.getString(R.string.child_model_phone_missing)
        else if (models.checkedRadioButtonId == R.id.child_model_none) models.check(R.id.child_model_phone)
    }

    // A cloud model needs a separate, explicit yes from the parent.
    private fun agree() {
        val tag = ModelSession.current?.config?.childTag ?: return models.check(R.id.child_model_none)
        with(ui) {
            val dialog = AlertDialog.Builder(host).create()
            dialog.setView(page {
                line(title(R.string.child_cloud_title, 24), 8)
                line(label(size = 15).apply { text = host.getString(R.string.child_cloud_detail, cloudName()) }, 14)
                line(button(R.string.child_cloud_agree, R.id.child_cloud_agree, primaryText).apply {
                    setOnClickListener {
                        agreed = tag
                        dialog.dismiss()
                    }
                }, 20)
                line(button(android.R.string.cancel).apply { setOnClickListener { dialog.dismiss() } })
            }.apply { background = null })
            dialog.setOnDismissListener { if (agreed != tag) models.check(R.id.child_model_none) }
            dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            dialog.window?.setBackgroundDrawable(shape(ink, 28))
            dialog.show()
        }
    }

    private fun start() {
        if (ChildPrefs(host).active) return show()
        val apps = boxes.filter { it.isChecked }.map { it.tag as String }
        val code = pin.text.toString()
        val message = when {
            apps.isEmpty() -> R.string.child_need_app
            !ChildPin.valid(code) -> R.string.child_need_pin
            code != again.text.toString() -> R.string.child_pin_mismatch
            else -> 0
        }
        if (message != 0) return Toast.makeText(host, message, Toast.LENGTH_SHORT).show()
        val service = ControlService.connected ?: return host.accessSettings()
        val selected = models.checkedRadioButtonId
        val tag = ModelSession.current?.config?.childTag
        val consent = ChildConsent(
            phone = selected == R.id.child_model_phone,
            cloud = agreed?.takeIf { selected == R.id.child_model_cloud && it == tag },
            screen = screen.isChecked && selected != R.id.child_model_none
        )
        val minutes = limits.findViewById<RadioButton>(limits.checkedRadioButtonId)?.tag as? Int ?: 30
        ChildPrefs(host).start(apps, code, minutes, consent, System.currentTimeMillis())
        pin.text.clear()
        again.text.clear()
        if (service.startChildMode()) return show()
        ChildPrefs(host).finish()
        Toast.makeText(host, R.string.control_settings_error, Toast.LENGTH_SHORT).show()
    }
}
