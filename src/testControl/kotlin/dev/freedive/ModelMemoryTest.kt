package dev.freedive

import android.content.SharedPreferences
import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

private class MemoryPrefs(val values: MutableMap<String, Any?> = mutableMapOf()) : SharedPreferences {
    override fun getAll(): Map<String, *> = values.toMap()
    override fun getString(key: String, defValue: String?) = if (key in values) values[key] as String? else defValue
    override fun getStringSet(key: String, defValues: Set<String>?) = throw UnsupportedOperationException()
    override fun getInt(key: String, defValue: Int) = values[key] as Int? ?: defValue
    override fun getLong(key: String, defValue: Long) = values[key] as Long? ?: defValue
    override fun getFloat(key: String, defValue: Float) = values[key] as Float? ?: defValue
    override fun getBoolean(key: String, defValue: Boolean) = values[key] as Boolean? ?: defValue
    override fun contains(key: String) = key in values
    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) = Unit
    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        val changes = mutableMapOf<String, Any?>()
        val removed = mutableSetOf<String>()
        fun put(key: String, value: Any?): SharedPreferences.Editor {
            changes[key] = value
            return this
        }
        override fun putString(key: String, value: String?) = put(key, value)
        override fun putStringSet(key: String, values: Set<String>?) = put(key, values)
        override fun putInt(key: String, value: Int) = put(key, value)
        override fun putLong(key: String, value: Long) = put(key, value)
        override fun putFloat(key: String, value: Float) = put(key, value)
        override fun putBoolean(key: String, value: Boolean) = put(key, value)
        override fun remove(key: String): SharedPreferences.Editor {
            removed += key
            changes.remove(key)
            return this
        }
        override fun clear(): SharedPreferences.Editor {
            removed += values.keys
            return this
        }
        override fun commit(): Boolean {
            removed.forEach(values::remove)
            values.putAll(changes)
            return true
        }
        override fun apply() {
            commit()
        }
    }
}

class ModelMemoryTest {
    private val local = PlannerConfig("http://127.0.0.1:8080/v1", "example/tiny:4b", noThinking = true)

    @Test fun aKeylessServerRoundTripsAndRestores() {
        val prefs = MemoryPrefs(mutableMapOf("follow_up_voice" to true))
        prefs.saveModel(local, TokenRates.parse("0.5", "2"))
        val saved = requireNotNull(prefs.savedModel())
        assertEquals(ModelProvider.CUSTOM, saved.provider)
        assertEquals(local.baseUrl, saved.baseUrl)
        assertEquals(local.model, saved.model)
        assertTrue(saved.noThinking)
        assertEquals("0.5", saved.rates?.input?.toPlainString())
        assertEquals(ModelResume.RESTORE, saved.resume)
        assertTrue(saved.config().isValid)
        assertEquals(true, prefs.values["follow_up_voice"])
    }

    @Test fun keysAndAccountTokensAreNeverWritten() {
        val prefs = MemoryPrefs()
        val key = "sk-example-only-0123456789"
        prefs.saveModel(PlannerConfig(ModelProvider.OPENAI.url, "gpt-example", key, provider = ModelProvider.OPENAI), null)
        assertFalse(prefs.values.values.any { it.toString().contains(key) })
        val saved = requireNotNull(prefs.savedModel())
        assertEquals("", saved.config().token)
        assertFalse(saved.config().isValid)
        assertEquals(ModelResume.KEY, saved.resume)

        val account = ProviderAccount.openRouter("example-only-token")
        val provider = ModelProvider.OPENROUTER
        prefs.saveModel(PlannerConfig(provider.url, "example/model", provider = provider, account = account,
            effort = "low"), null)
        assertFalse(prefs.values.values.any { it.toString().contains("example-only-token") })
        assertEquals(setOf("model_provider", "model_id", "model_no_thinking", "model_effort", "model_access"),
            prefs.values.keys)
        val signedIn = requireNotNull(prefs.savedModel())
        assertEquals(ModelResume.SIGN_IN, signedIn.resume)
        assertEquals("low", signedIn.effort)
        assertNull(signedIn.config().account)
    }

    @Test fun aCustomServerWithAKeyAsksForItAgain() {
        val prefs = MemoryPrefs()
        prefs.saveModel(PlannerConfig("https://example.org/v1", "tiny", "fake-credential"), null)
        assertEquals(ModelResume.KEY, prefs.savedModel()?.resume)
        assertEquals("https://example.org/v1", prefs.savedModel()?.baseUrl)
    }

    @Test fun phoneModelRestoresAndChatGptNeedsSignIn() {
        val prefs = MemoryPrefs()
        prefs.saveModel(PlannerConfig.phone(), null)
        assertEquals(ModelResume.RESTORE, prefs.savedModel()?.resume)
        assertTrue(requireNotNull(prefs.savedModel()).config().phone)
        val chat = SavedModel(ModelProvider.CHATGPT, ModelProvider.CHATGPT.url, "example")
        assertEquals(ModelResume.SIGN_IN, chat.resume)
    }

    @Test fun aPairedComputerIsNotRestored() {
        val prefs = MemoryPrefs()
        val paired = PlannerConfig("https://192.168.1.20:8443/v1", "local-example", "example-pairing-token",
            provider = ModelProvider.PAIRED, pin = ByteArray(32) { 7 })
        prefs.saveModel(paired, null)
        assertNull(prefs.savedModel())
    }

    @Test fun forgetClearsOnlyTheModel() {
        val prefs = MemoryPrefs(mutableMapOf("quick_navigation" to false))
        prefs.saveModel(local, TokenRates.parse("1", "1"))
        prefs.forgetModel()
        assertNull(prefs.savedModel())
        assertEquals(mapOf("quick_navigation" to false), prefs.values)
    }

    @Test fun corruptOrTamperedEntriesAreIgnored() {
        fun saved(vararg changes: Pair<String, Any?>) = MemoryPrefs().apply {
            saveModel(local, null)
            values.putAll(changes)
        }.savedModel()
        assertNotNull(saved())
        assertNull(saved("model_provider" to "MISSING"))
        assertNull(saved("model_provider" to 3))
        assertNull(saved("model_id" to " padded"))
        assertNull(saved("model_id" to "tiny\u202etest"))
        assertNull(saved("model_url" to "http://example.org/v1"))
        assertNull(saved("model_url" to "https://example.org/v1?key=x"))
        assertNull(saved("model_access" to "token"))
        assertNull(saved("model_no_thinking" to "yes"))
        assertNull(saved("model_provider" to "PHONE", "model_id" to "other"))
        assertNull(saved("model_rate_in" to "-1")?.rates)
        assertNull(MemoryPrefs().savedModel())
    }

    @Test fun aRestoredSelectionStartsWithoutScreenConsent() {
        val saved = requireNotNull(MemoryPrefs().apply { saveModel(local, null) }.savedModel())
        val session = ModelSession(saved.config(), saved.rates)
        assertEquals(ScreenAccess.GOAL, session.access)
        assertFalse(session.live || session.earlyPlanning)
        session.config.let { assertTrue(it.token.isEmpty() && it.account == null) }
    }

    private fun vault() = KeyVault(File(Files.createTempDirectory("vault").toFile(), "model_key"), TestKeys())

    @Test fun aRememberedKeyReconnectsTheSameProvider() {
        val prefs = MemoryPrefs()
        val vault = vault()
        val config = PlannerConfig(ModelProvider.OPENAI.url, "gpt-example", "sk-test-123", provider = ModelProvider.OPENAI)
        prefs.saveModel(config, null)
        vault.save(config.provider, config.baseUrl, config.token)
        assertFalse(prefs.values.values.any { it.toString().contains("sk-test-123") })
        val session = requireNotNull(prefs.openKey(vault, requireNotNull(prefs.savedModel())))
        assertEquals("sk-test-123", session.config.token)
        assertTrue(session.config.isValid)
        assertEquals(ScreenAccess.GOAL, session.access)
        assertFalse(KEY_LOST in prefs.values)
    }

    @Test fun anUnreadableKeyIsDroppedAndAskedForAgain() {
        val prefs = MemoryPrefs()
        val keys = TestKeys()
        val vault = KeyVault(File(Files.createTempDirectory("vault").toFile(), "model_key"), keys)
        val config = PlannerConfig("https://first.example/v1", "tiny", "sk-test-123")
        prefs.saveModel(config, null)
        vault.save(config.provider, config.baseUrl, config.token)
        keys.key = null
        val saved = requireNotNull(prefs.savedModel())
        assertNull(prefs.openKey(vault, saved))
        assertEquals(true, prefs.values[KEY_LOST])
        assertFalse(vault.exists)
        assertEquals(ModelResume.KEY, prefs.savedModel()?.resume)
        prefs.saveModel(config, null)
        assertFalse(KEY_LOST in prefs.values)
    }

    @Test fun aKeyForAnotherAddressIsNotUsed() {
        val prefs = MemoryPrefs()
        val vault = vault()
        prefs.saveModel(PlannerConfig("https://first.example/v1", "tiny", "sk-test-123"), null)
        vault.save(ModelProvider.CUSTOM, "https://first.example/v1", "sk-test-123")
        prefs.values["model_url"] = "https://other.example/v1"
        assertNull(prefs.openKey(vault, requireNotNull(prefs.savedModel())))
        assertFalse(vault.exists)
        assertFalse(KEY_LOST in prefs.values)
    }

    @Test fun withoutAStoredKeyNothingChanges() {
        val prefs = MemoryPrefs()
        prefs.saveModel(PlannerConfig("https://first.example/v1", "tiny", "sk-test-123"), null)
        val before = prefs.values.toMap()
        assertNull(prefs.openKey(vault(), requireNotNull(prefs.savedModel())))
        assertEquals(before, prefs.values)
    }
}
