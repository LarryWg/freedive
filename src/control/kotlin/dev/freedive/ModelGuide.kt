package dev.freedive

import android.content.Intent
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout

// Suggestions from the trials in docs/performance.md. Never use these for routing or access.
internal enum class ModelAdvice(val displayName: String, val label: Int, val detail: Int) {
    ASTRA("GPT-6.3 Astra", R.string.model_guide_first, R.string.model_guide_astra),
    TERRA("GPT-6.1 Terra", R.string.model_guide_multi, R.string.model_guide_terra),
    SOL("GPT-6.2 Sol", R.string.model_guide_supervised, R.string.model_guide_sol),
    QWEN("Qwen3.5-4B", R.string.model_guide_testing, R.string.model_guide_qwen),
    UNRATED("", R.string.model_guide_unrated, R.string.model_guide_unrated_detail)
}

internal fun ModelProvider.advice(model: String): ModelAdvice {
    val id = model.lowercase()
    val local = this == ModelProvider.CUSTOM || this == ModelProvider.LM_STUDIO || this == ModelProvider.OLLAMA
    if (local || this == ModelProvider.OPENROUTER) {
        when (id.removePrefix("qwen/")) {
            "qwen3.5:4b", "qwen3.5-4b" -> return ModelAdvice.QWEN
        }
    }
    val openAI = when (this) {
        ModelProvider.OPENAI, ModelProvider.CHATGPT, ModelProvider.CUSTOM -> id
        ModelProvider.OPENROUTER -> id.takeIf { it.startsWith("openai/") }?.removePrefix("openai/")
        else -> null
    }
    return when (openAI) {
        "gpt-6.3-astra" -> ModelAdvice.ASTRA
        "gpt-6.1-terra" -> ModelAdvice.TERRA
        "gpt-6.2-sol" -> ModelAdvice.SOL
        else -> ModelAdvice.UNRATED
    }
}

internal fun ControlViews.modelHint(provider: ModelProvider, model: String, images: ImageSupport): String {
    val input = when (provider.imageSupport(model, images)) {
        ImageSupport.SUPPORTED -> R.string.model_guide_images
        ImageSupport.UNSUPPORTED -> R.string.model_guide_text
        ImageSupport.UNKNOWN -> R.string.model_guide_unknown
    }
    return context.getString(R.string.model_guide_pair, context.getString(provider.advice(model).label), context.getString(input))
}

class ModelGuide : PipSettingsPage() {
    override fun onResume() {
        super.onResume()
        val session = ModelSession.current
        with(ControlViews(this)) {
            setContentView(page {
                header(R.string.model_guide_title) { finish() }
                val config = session?.config
                val current = config?.provider?.advice(config.model) ?: ModelAdvice.UNRATED
                val selection = option(R.string.control_model_setup, R.string.model_guide_connect, R.drawable.pip_model,
                    R.drawable.model_next, R.id.control_model).apply {
                    if (config != null) {
                        val access = when (session.access) {
                            ScreenAccess.GOAL -> R.string.model_guide_goal
                            ScreenAccess.CONTROLS -> R.string.model_guide_controls
                            ScreenAccess.IMAGES -> R.string.model_guide_shared
                        }
                        val model = if (config.phone) getString(R.string.provider_phone) else config.model
                        text = itemText(model, getString(R.string.model_guide_pair, getString(current.label),
                            getString(access)))
                    }
                    setOnClickListener { startActivity(Intent(context, ModelSettings::class.java)) }
                }
                if (config != null) section(R.string.model_guide_current)
                line(selection, if (config == null) 18 else 8)
                if (config != null && current == ModelAdvice.UNRATED) line(label(current.detail, 14))
                line(title(R.string.model_guide_compare, 17).apply {
                    compoundDrawablePadding = dp(10)
                    setCompoundDrawablesRelativeWithIntrinsicBounds(icon(R.drawable.pip_guide, mint), null, null, null)
                }, 24)
                for (advice in ModelAdvice.entries) {
                    if (advice == ModelAdvice.UNRATED) continue
                    line(column().apply {
                        setPadding(dp(16), dp(12), dp(16), dp(13))
                        background = shape(card, 22)
                        addView(label(advice.label, 13, mint).apply {
                            typeface = strong
                            gravity = Gravity.CENTER
                            setPadding(dp(10), dp(5), dp(10), dp(5))
                            background = shape(if (dark) ink else surface, 14)
                        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                        line(title(0, 19).apply { text = advice.displayName }, 6)
                        line(label(advice.detail, 15), 4)
                    })
                }
                line(label(R.string.model_guide_evidence, 14), 16)
            })
        }
    }
}
