package dev.freedive

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import androidx.core.content.edit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

internal enum class ModelResume { RESTORE, KEY, SIGN_IN }

// The provider and model survive a restart. A key survives only in KeyVault. Tokens and screen consent do not.
internal class SavedModel(
    val provider: ModelProvider,
    val baseUrl: String,
    val model: String,
    val noThinking: Boolean = false,
    val effort: String? = null,
    val rates: TokenRates? = null,
    private val access: String = NO_KEY
) {
    fun config(token: String = "") = if (provider == ModelProvider.PHONE) PlannerConfig.phone()
        else PlannerConfig(baseUrl, model, token, noThinking, provider)

    val resume get() = when {
        access == ACCOUNT || provider == ModelProvider.CHATGPT -> ModelResume.SIGN_IN
        access == KEY || !config().isValid -> ModelResume.KEY
        else -> ModelResume.RESTORE
    }

    fun resumeText(context: Context): String = context.getString(
        if (resume == ModelResume.SIGN_IN) R.string.model_saved_sign_in else R.string.model_saved_key, model)

    companion object {
        const val NO_KEY = "none"
        const val KEY = "key"
        const val ACCOUNT = "account"
    }
}

internal const val KEY_REMEMBER = "model_key_remember"
internal const val KEY_LOST = "model_key_lost"

private val savedKeys = listOf("model_provider", "model_url", "model_id", "model_no_thinking", "model_effort",
    "model_access", "model_rate_in", "model_rate_out", KEY_LOST)

internal fun SharedPreferences.saveModel(config: PlannerConfig, rates: TokenRates?) = edit {
    putString("model_provider", config.provider.name)
    if (config.provider == ModelProvider.CUSTOM) putString("model_url", config.baseUrl) else remove("model_url")
    putString("model_id", config.model)
    putBoolean("model_no_thinking", config.noThinking)
    if (config.effort != null) putString("model_effort", config.effort) else remove("model_effort")
    putString("model_access", when {
        config.account != null -> SavedModel.ACCOUNT
        config.token.isNotEmpty() -> SavedModel.KEY
        else -> SavedModel.NO_KEY
    })
    if (rates != null) {
        putString("model_rate_in", rates.input.toPlainString())
        putString("model_rate_out", rates.output.toPlainString())
    } else {
        remove("model_rate_in")
        remove("model_rate_out")
    }
    remove(KEY_LOST)
}

internal fun SharedPreferences.forgetModel() = edit { savedKeys.forEach(::remove) }

internal fun SharedPreferences.savedModel(): SavedModel? = try {
    val provider = ModelProvider.entries.firstOrNull { it.name == getString("model_provider", null) }
    val model = getString("model_id", null)?.takeIf { it.validModelId() }
    val access = getString("model_access", null)
        ?.takeIf { it == SavedModel.NO_KEY || it == SavedModel.KEY || it == SavedModel.ACCOUNT }
    val url = if (provider == ModelProvider.CUSTOM) getString("model_url", null) else provider?.url
    val effort = getString("model_effort", null)
    when {
        // A paired computer needs its certificate pin, which is never saved. Scan the code again.
        provider == null || provider == ModelProvider.PAIRED || model == null || access == null || url == null -> null
        provider == ModelProvider.PHONE && model != PlannerConfig.PHONE_MODEL -> null
        provider == ModelProvider.CUSTOM && PlannerConfig(url, model).modelsEndpoint == null -> null
        effort != null && !effort.validModelId() -> null
        else -> SavedModel(provider, url, model, getBoolean("model_no_thinking", false), effort,
            TokenRates.parse(getString("model_rate_in", null).orEmpty(), getString("model_rate_out", null).orEmpty()),
            access)
    }
} catch (_: ClassCastException) {
    null
}

internal val Context.modelMemory: SharedPreferences
    get() = getSharedPreferences("control_options", Context.MODE_PRIVATE)

// Returns false when a key that should be remembered could not be saved.
internal fun Context.rememberModel(config: PlannerConfig, rates: TokenRates?, keepKey: Boolean = false): Boolean {
    val vault = keyVault
    if (config.provider == ModelProvider.PAIRED) {
        forgetRememberedModel()
        return true
    }
    modelMemory.saveModel(config, rates)
    if (!keepKey || config.token.isEmpty() || config.account != null) {
        vault.forget()
        return true
    }
    return vault.save(config.provider, config.baseUrl, config.token)
}

internal fun Context.forgetRememberedModel() {
    modelMemory.forgetModel()
    keyVault.forget()
}

internal fun SharedPreferences.openKey(vault: KeyVault, saved: SavedModel): ModelSession? {
    when (val stored = vault.open(saved.provider, saved.baseUrl)) {
        is StoredKey.Found -> {
            val config = saved.config(stored.token)
            if (config.isValid) return ModelSession(config, saved.rates)
            vault.forget()
        }
        StoredKey.Unreadable -> Unit
        StoredKey.Missing -> return null
    }
    edit { putBoolean(KEY_LOST, true) }
    return null
}

private val restoreChecked = AtomicBoolean()

// Restore once per process. Never prompt or restore screen consent.
internal fun Context.restoreModel() {
    if (!restoreChecked.compareAndSet(false, true) || ModelSession.current != null) return
    val memory = applicationContext.modelMemory
    val saved = memory.savedModel() ?: return
    if (saved.resume == ModelResume.KEY) {
        memory.openKey(keyVault, saved)?.let { ModelSession.current = it }
        return
    }
    if (saved.resume != ModelResume.RESTORE) return
    fun use() {
        val again = memory.savedModel()
        if (ModelSession.current == null && again != null && again.resume == ModelResume.RESTORE &&
            again.provider == saved.provider && again.model == saved.model) {
            ModelSession.current = ModelSession(again.config(), again.rates)
        }
    }
    if (saved.provider != ModelProvider.PHONE) return use()
    val main = Handler(Looper.getMainLooper())
    thread(name = "model-restore") {
        if (phoneModelSetup() == PhoneSetup.READY) main.post(::use)
    }
}
