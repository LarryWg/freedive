package dev.freedive

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.Toast

internal fun Activity.microphoneSettings() {
    try {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(this, R.string.pip_mic_off, Toast.LENGTH_LONG).show()
    } catch (_: SecurityException) {
        Toast.makeText(this, R.string.pip_mic_off, Toast.LENGTH_LONG).show()
    }
}

internal fun Activity.accessSettings() {
    fun open() {
        try {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.control_settings_error, Toast.LENGTH_LONG).show()
        } catch (_: SecurityException) {
            Toast.makeText(this, R.string.control_settings_error, Toast.LENGTH_LONG).show()
        }
    }
    if (ControlService.connected != null) return open()

    with(ControlViews(this)) {
        val dialog = AlertDialog.Builder(this@accessSettings).create()
        dialog.setView(page {
            line(title(R.string.control_heading, 24), 8)
            line(label(R.string.control_disclosure, 15), 14)
            line(label(R.string.control_privacy, 15), 12)
            line(label(R.string.pip_setup_step, 15, primaryText), 16)
            line(button(R.string.control_open_settings, R.id.control_access, primaryText).apply {
                setOnClickListener {
                    dialog.dismiss()
                    open()
                }
            }, 20)
            line(button(android.R.string.cancel).apply { setOnClickListener { dialog.dismiss() } })
        }.apply { background = null })
        dialog.window?.setBackgroundDrawable(shape(ink, 28))
        dialog.show()
    }
}

internal fun ControlViews.radioChoice(id: Int, name: Int, detail: String) = RadioButton(context).apply {
    this.id = id
    text = itemText(name, detail)
    minHeight = dp(56)
    typeface = font
    textSize = 16f
    setTextColor(primaryText)
    setLineSpacing(dp(3).toFloat(), 1f)
    setPaddingRelative(dp(10), dp(14), dp(16), dp(14))
    buttonDrawable = InsetDrawable(buttonDrawable, dp(10), 0, 0, 0)
    buttonTintList = ColorStateList.valueOf(mint)
    background = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_checked), ripple(card, 20).apply {
            (getDrawable(0) as GradientDrawable).setStroke(dp(2), mint)
        })
        addState(intArrayOf(), ripple(card, 20))
    }
    isSaveEnabled = false
    filterTouchesWhenObscured = true
}

internal fun ControlViews.settingsGroup(vararg rows: View) = column().apply {
    background = shape(card, 24)
    clipToOutline = true
    rows.forEachIndexed { index, row ->
        if (index > 0) addView(View(context).apply { setBackgroundColor(stroke) },
            LinearLayout.LayoutParams(MATCH_PARENT, 1).apply { marginStart = dp(66) })
        line(row, 0)
    }
}

internal fun ControlViews.settingsRow(
    name: Int, glyph: Int, id: Int, detail: String? = null, open: () -> Unit
) = button(name, id, card).apply {
    if (detail != null) {
        typeface = font
        text = itemText(name, detail)
    }
    val tint = when (glyph) {
        R.drawable.pip_model, R.drawable.pip_entries, R.drawable.pip_tools, R.drawable.model_route ->
            if (dark) 0xFFC7BEFF else 0xFF674FB3
        R.drawable.pip_sharing, R.drawable.pip_appearance, R.drawable.model_device ->
            if (dark) 0xFF93E5DC else 0xFF18796E
        else -> mint.toLong()
    }.toInt()
    val tile = shape(tint and 0xFFFFFF or (if (dark) 0x26000000 else 0x1B000000), 13)
    tile.setSize(dp(38), dp(38))
    val badge = LayerDrawable(arrayOf(tile, icon(glyph, tint))).apply {
        setLayerSize(1, dp(21), dp(21))
        setLayerGravity(1, Gravity.CENTER)
    }
    gravity = Gravity.START or Gravity.CENTER_VERTICAL
    textSize = 16f
    setTextColor(primaryText)
    setLineSpacing(dp(2).toFloat(), 1f)
    minHeight = dp(64)
    val inset = dp(if (compact) 12 else 15)
    setPaddingRelative(inset, dp(11), inset, dp(11))
    compoundDrawablePadding = dp(if (compact) 10 else 13)
    setCompoundDrawablesRelativeWithIntrinsicBounds(badge, null, icon(R.drawable.model_next, muted), null)
    background = ripple(card, 0)
    setOnClickListener { open() }
}

internal fun ControlViews.phoneCard(
    name: Int, detail: Int, action: Int, id: Int, pose: Int, open: () -> Unit
): View {
    val colors = if (dark) intArrayOf(0xFF563345.toInt(), 0xFF4B3547.toInt(), 0xFF443853.toInt())
        else intArrayOf(0xFFFFE3DC.toInt(), 0xFFFFE6ED.toInt(), 0xFFEDE1FF.toInt())
    val fill = GradientDrawable(GradientDrawable.Orientation.TL_BR, colors).apply { cornerRadius = dp(26).toFloat() }
    val stacked = config.fontScale > 1.6f && config.screenWidthDp < 370
    return object : LinearLayout(context) {
        override fun getAccessibilityClassName() = Button::class.java.name
    }.apply {
        this.id = id
        gravity = Gravity.CENTER_VERTICAL
        orientation = if (stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        background = RippleDrawable(ColorStateList.valueOf(0x18AF3460), fill, null)
        isFocusable = true
        filterTouchesWhenObscured = true
        contentDescription = listOf(name, detail, action).joinToString(". ") { context.getString(it) }
        setOnClickListener { open() }
        val inset = dp(if (compact) 16 else 21)
        val copy = column().apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            setPaddingRelative(inset, dp(18), if (stacked) inset else 0, dp(18))
            line(title(name, 21), 0)
            line(label(detail, 14), 3)
            addView(label(action, 14, if (dark) ink else Color.WHITE).apply {
                typeface = strong
                gravity = Gravity.CENTER
                minHeight = dp(35)
                background = shape(mint, 24)
                setPaddingRelative(dp(15), dp(7), dp(10), dp(7))
                compoundDrawablePadding = dp(4)
                setCompoundDrawablesRelativeWithIntrinsicBounds(null, null,
                    icon(R.drawable.model_next, currentTextColor), null)
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(14) })
        }
        addView(copy, if (stacked) LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
            else LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        if (!stacked) {
            val width = dp(if (compact) 106 else (config.screenWidthDp * 36 / 100).coerceIn(108, 168))
            addView(PipPortrait(context, scene = false, pose = pose, interactive = false), width, dp(if (compact) 105 else 144))
        }
    }
}

class PipSettings : PipSettingsPage() {
    private val ui by lazy { ControlViews(this) }

    override fun onResume() {
        super.onResume()
        val connected = ControlService.connected != null
        val config = ModelSession.current?.config
        val model = when {
            config == null -> getString(R.string.control_model_setup)
            config.phone -> getString(R.string.provider_phone)
            else -> config.model
        }
        val sharing = getString(when {
            agentLive && agentVision -> R.string.pip_live_vision_mode
            agentLive -> R.string.pip_live_text_mode
            agentVision -> R.string.pip_share_images
            agentScreenAccess -> R.string.pip_share_controls
            else -> R.string.pip_share_goal
        })
        val appearances = listOf(R.string.pip_auto_theme, R.string.pip_light_mode, R.string.pip_dark_mode)
        with(ui) {
            setContentView(page {
                header(R.string.pip_settings) { finish() }
                line(phoneCard(R.string.pip_phone_settings,
                    if (connected) R.string.pip_phone_connected else R.string.pip_phone_settings_detail,
                    R.string.pip_manage, R.id.pip_phone_settings, R.drawable.pip_done) {
                    startActivity(Intent(context, PhoneControls::class.java))
                }, 16)
                section(R.string.pip_setup_group)
                line(settingsGroup(
                    settingsRow(R.string.pip_model, R.drawable.pip_model, R.id.control_model, model) {
                        startActivity(Intent(context, ModelSettings::class.java))
                    }.apply {
                        maxLines = 3
                        ellipsize = TextUtils.TruncateAt.END
                    },
                    settingsRow(R.string.pip_privacy, R.drawable.pip_sharing, R.id.pip_sharing, sharing) {
                        startActivity(Intent(context, ScreenSharing::class.java))
                    },
                    settingsRow(R.string.pip_voice_settings, R.drawable.pip_mic, R.id.pip_voice_settings,
                        getString(R.string.pip_voice_summary)) {
                        startActivity(Intent(context, VoiceSettings::class.java))
                    }
                ), 10)
                section(R.string.pip_personalize)
                line(settingsGroup(
                    settingsRow(R.string.pip_appearance, R.drawable.pip_appearance, R.id.pip_appearance) {
                        pipChoice(R.string.pip_appearance, appearances, "appearance") {
                            ControlService.connected?.refreshAppearance()
                            recreate()
                        }
                    },
                    settingsRow(R.string.pip_skills, R.drawable.chat_star, R.id.pip_skills) {
                        startActivity(Intent(context, PipSkills::class.java))
                    },
                    settingsRow(R.string.pip_entries, R.drawable.pip_entries, R.id.pip_entries) {
                        startActivity(Intent(context, PipEntrySettings::class.java))
                    }
                ), 10)
                fun guide(name: Int, screen: Class<out PipSettingsPage>) = button(name, color = ink).apply {
                    setTextColor(mint)
                    setOnClickListener { startActivity(Intent(context, screen)) }
                }
                row(guide(R.string.intro_review, PipSetup::class.java),
                    guide(R.string.model_guide_title, ModelGuide::class.java).apply {
                        id = R.id.model_guide
                        tooltipText = getString(R.string.model_guide_intro)
                    },
                    gap = 10, stack = compact)
                if (!entered) {
                    for (i in 1 until childCount) getChildAt(i).arrive(20L * minOf(i, 5))
                    entered = true
                }
            })
        }
    }

    private var entered = false
}
