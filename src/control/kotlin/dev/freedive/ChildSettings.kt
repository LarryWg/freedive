package dev.freedive

import android.app.Activity
import android.app.AlertDialog
import android.content.res.ColorStateList
import android.os.Bundle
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
import android.widget.Toast
import androidx.core.view.isVisible

class ChildSettings : Activity() {
    private val ui by lazy { ControlViews(this) }
    private val boxes = mutableListOf<CheckBox>()
    private lateinit var list: LinearLayout
    private lateinit var models: RadioGroup
    private lateinit var phone: RadioButton
    private lateinit var cloud: RadioButton
    private lateinit var screen: Switch
    private lateinit var pin: EditText
    private lateinit var again: EditText
    private lateinit var limits: RadioGroup
    private val model = ModelSession.current
    private var agreed: String? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        preparePipWindow()
        with(ui) {
            list = column()
            phone = choice(R.string.child_model_phone, R.id.child_model_phone).apply { available(false) }
            cloud = choice(R.string.child_model_cloud, R.id.child_model_cloud)
            val config = model?.config
            val cloudReady = config != null && !config.phone && config.isValid && !config.isRealtime
            cloud.isVisible = cloudReady
            if (cloudReady) cloud.text = getString(R.string.child_model_cloud_named, cloudName())
            models = RadioGroup(this@ChildSettings).apply {
                addView(choice(R.string.child_model_none, R.id.child_model_none))
                addView(phone)
                addView(cloud)
                check(R.id.child_model_none)
                setOnCheckedChangeListener { _, checked ->
                    if (checked == R.id.child_model_cloud && agreed != config?.childTag) agree()
                    screen.isEnabled = checked != R.id.child_model_none
                    if (!screen.isEnabled) screen.isChecked = false
                }
            }
            screen = Switch(this@ChildSettings).apply {
                id = R.id.child_screen
                text = itemText(R.string.child_screen, getString(R.string.child_screen_detail))
                typeface = font
                textSize = 16f
                setTextColor(primaryText)
                minHeight = dp(56)
                isEnabled = false
                isSaveEnabled = false
                filterTouchesWhenObscured = true
            }
            pin = pinField(R.string.child_pin_hint, R.id.child_pin)
            again = pinField(R.string.child_pin_again, R.id.child_pin_again)
            limits = RadioGroup(this@ChildSettings).apply {
                for (minutes in listOf(15, 30, 60, 0)) addView(choice(0, View.generateViewId()).apply {
                    tag = minutes
                    text = if (minutes == 0) getString(R.string.child_no_limit)
                        else resources.getQuantityString(R.plurals.child_minutes, minutes, minutes)
                    if (minutes == 30) isChecked = true
                })
            }
            setContentView(page {
                header(R.string.child_mode) { finish() }
                line(label(R.string.child_intro), 16)
                section(R.string.child_apps)
                line(list, 4)
                list.line(label(R.string.child_loading), 0)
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
            })
        }
        Thread {
            val apps = agentDirectory().entries()
            val ready = phoneModelAvailable()
            runOnUiThread { if (!isDestroyed) fill(apps, ready) }
        }.start()
    }

    override fun onResume() {
        super.onResume()
        // A running session can only end with the PIN.
        if (ChildPrefs(this).active) finish()
    }

    private fun cloudName() = model?.config?.let { getString(it.provider.title) + " (" + it.model + ")" }.orEmpty()

    private fun ControlViews.choice(title: Int, viewId: Int) = RadioButton(this@ChildSettings).apply {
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
            val box = CheckBox(this@ChildSettings).apply {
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
        if (!phoneReady) phone.text = getString(R.string.child_model_phone_missing)
        else if (models.checkedRadioButtonId == R.id.child_model_none) models.check(R.id.child_model_phone)
    }

    // A cloud model needs a separate, explicit yes from the parent.
    private fun agree() {
        val tag = model?.config?.childTag ?: return models.check(R.id.child_model_none)
        with(ui) {
            val dialog = AlertDialog.Builder(this@ChildSettings).create()
            dialog.setView(page {
                line(title(R.string.child_cloud_title, 24), 8)
                line(label(size = 15).apply { text = getString(R.string.child_cloud_detail, cloudName()) }, 14)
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
        val apps = boxes.filter { it.isChecked }.map { it.tag as String }
        val code = pin.text.toString()
        val message = when {
            apps.isEmpty() -> R.string.child_need_app
            !ChildPin.valid(code) -> R.string.child_need_pin
            code != again.text.toString() -> R.string.child_pin_mismatch
            else -> 0
        }
        if (message != 0) return Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        val service = ControlService.connected ?: return accessSettings()
        val selected = models.checkedRadioButtonId
        val consent = ChildConsent(
            phone = selected == R.id.child_model_phone,
            cloud = agreed?.takeIf { selected == R.id.child_model_cloud && it == model?.config?.childTag },
            screen = screen.isChecked && selected != R.id.child_model_none
        )
        val minutes = findViewById<RadioButton>(limits.checkedRadioButtonId)?.tag as? Int ?: 30
        ChildPrefs(this).start(apps, code, minutes, consent, System.currentTimeMillis())
        pin.text.clear()
        again.text.clear()
        if (service.startChildMode()) return finish()
        ChildPrefs(this).finish()
        Toast.makeText(this, R.string.control_settings_error, Toast.LENGTH_SHORT).show()
    }
}
