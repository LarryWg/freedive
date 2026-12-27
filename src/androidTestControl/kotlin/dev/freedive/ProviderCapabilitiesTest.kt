package dev.freedive

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.view.View
import android.widget.EditText
import android.widget.CompoundButton
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderCapabilitiesTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun settings(config: PlannerConfig, activity: Class<out Activity>, verify: Activity.() -> Unit) {
        val before = ModelSession.current
        ModelSession.current = ModelSession(config, null)
        val host = instrumentation.startActivitySync(Intent(context, activity)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        try {
            host.awaitCommandFocus()
            instrumentation.runOnMainSync { host.verify() }
        } finally {
            instrumentation.runOnMainSync {
                host.finish()
                ModelSession.current = before
            }
        }
    }

    @Test fun guideSeparatesTaskAdviceFromCurrentScreenSharing() {
        val provider = ModelProvider.OPENAI
        val config = PlannerConfig(provider.url, "gpt-6.3-astra", "synthetic", provider = provider)
        settings(config, ModelGuide::class.java) {
            val current = findViewById<TextView>(R.id.control_model).text.toString()
            assertTrue(current.contains(config.model))
            assertTrue(current.contains(getString(R.string.model_guide_first)))
            assertTrue(current.contains(getString(R.string.model_guide_goal)))
            assertFalse(agentScreenAccess)
            assertFalse(agentVision)
            assertEquals(0, ModelSession.current?.requests)
        }
    }

    private fun checkImages(provider: ModelProvider, id: String, compatible: Boolean) {
        val config = PlannerConfig(provider.url, id, "synthetic", provider = provider)
        settings(config, ScreenSharing::class.java) {
            val images = findViewById<CompoundButton>(R.id.agent_vision)
            assertFalse(images.isChecked)
            val allowed = compatible && Build.VERSION.SDK_INT >= 34
            assertEquals(id, allowed, images.isEnabled)
            findViewById<CompoundButton>(R.id.agent_screen_access).performClick()
            assertEquals(id, allowed, images.isEnabled)
            if (!compatible) assertTrue(images.text.contains(getString(R.string.pip_vision_unsupported)))
            assertFalse(agentVision)
            if (allowed) images.performClick() else agentVision = true
            assertEquals(id, allowed, agentVision)
        }
    }

    @Test fun deepSeekFlashSupportsImagesAfterExplicitConsent() =
        checkImages(ModelProvider.DEEPSEEK, "deepseek-flash", true)

    @Test fun deepSeekProKeepsControlsOnly() =
        checkImages(ModelProvider.DEEPSEEK, "deepseek-v4-pro", false)

    @Test fun textOnlyReasoningCannotEnableScreenshotSharing() =
        checkImages(ModelProvider.OPENAI, "o3-mini", false)

    @Test fun unconfirmedImagesWarnBeforeOptInForBothRequestsAndLiveMode() {
        val config = PlannerConfig("https://example.test/v1", "realtime/demo")
        settings(config, ScreenSharing::class.java) {
            findViewById<CompoundButton>(R.id.agent_screen_access).performClick()
            val images = findViewById<CompoundButton>(R.id.agent_vision)
            assertFalse(images.isChecked)
            if (Build.VERSION.SDK_INT < 34) {
                assertFalse(images.isEnabled)
                assertTrue(images.text.contains(getString(R.string.pip_vision_off)))
                return@settings
            }
            assertTrue(images.text.contains(getString(R.string.pip_vision_unknown)))
            findViewById<CompoundButton>(R.id.agent_live).performClick()
            assertTrue(images.text.contains(getString(R.string.pip_vision_unknown_live)))
            assertFalse(agentVision)
            images.performClick()
            assertTrue(agentVision)
        }
    }

    @Test fun audioOnlyModelsCannotReplaceTheSelectedChatPlanner() {
        val provider = ModelProvider.OPENAI
        val config = PlannerConfig(provider.url, "gpt-5-mini", "synthetic", provider = provider)
        settings(config, ModelSettings::class.java) {
            val field = findViewById<EditText>(R.id.model_id)
            for (id in listOf("gpt-realtime-translate", "gpt-realtime-whisper", "whisper-1")) {
                field.setText(id)
                findViewById<View>(R.id.model_apply).performClick()
                assertTrue(id, ModelSession.current?.config === config)
                assertTrue(id, !field.error.isNullOrBlank())
            }
        }
    }

    @Test fun aGeminiAudioOrEmbeddingChoiceCannotDisplaceTheCurrentChatModel() {
        val provider = ModelProvider.GEMINI
        val config = PlannerConfig(provider.url, "gemini-2.5-flash", "synthetic", provider = provider)
        settings(config, ModelSettings::class.java) {
            val field = findViewById<EditText>(R.id.model_id)
            for (id in listOf("gemini-embedding-001", "models/gemini-3.8-flash-tts")) {
                field.setText(id)
                findViewById<View>(R.id.model_apply).performClick()
                assertTrue(id, ModelSession.current?.config === config)
                assertEquals(getString(R.string.gemini_planner_hint), field.error)
            }
        }
    }

    @Test fun catalogsReadOnlyTheRelevantProviderInputCapabilities() {
        fun read(provider: ModelProvider, json: String) =
            parseModelCatalog(json.toByteArray(), provider).associate { it.id to it.images }
        val router = """{"data":[
            {"architecture":{"input_modalities":["image","text"]},"id":"visual"},
            {"id":"plain","architecture":{"output_modalities":["text","image"],"input_modalities":["text"]}},
            {"id":"pictures","architecture":{"output_modalities":["image"],"input_modalities":["text"]}},
            {"id":"pictures","architecture":null},
            {"id":"voice","architecture":{"input_modalities":["image"],"output_modalities":["audio"]}},
            {"id":"voice","architecture":{"output_modalities":["text"]}},
            {"id":"missing","architecture":null},
            {"id":"conflict","architecture":{"input_modalities":["image"]}},
            {"id":"conflict","architecture":{"input_modalities":["text"]}}
        ]}"""
        val expected = mapOf("visual" to ImageSupport.SUPPORTED, "plain" to ImageSupport.UNSUPPORTED,
            "missing" to ImageSupport.UNKNOWN, "conflict" to ImageSupport.UNSUPPORTED)
        assertEquals(expected, read(ModelProvider.OPENROUTER, router))
        assertEquals(expected, read(ModelProvider.CUSTOM, router))
        assertTrue(read(ModelProvider.OPENAI, router).values.all { it == ImageSupport.UNKNOWN })
        val claude = """{"data":[{"id":"test","capabilities":{"image_input":{"supported":false}}}]}"""
        assertEquals(ImageSupport.UNSUPPORTED, read(ModelProvider.ANTHROPIC, claude)["test"])
        val chat = """{"models":[
            {"visibility":"list","slug":"test","input_modalities":["text","image"]},
            {"visibility":"list","slug":"gpt-realtime-2.1"},
            {"visibility":"list","slug":"gpt-live-1.2"}
        ]}"""
        assertEquals(ImageSupport.SUPPORTED, chatGptCatalog(chat.toByteArray()).single().images)
    }

    @Test fun nonImageModalitiesTakePriorityOverModelNameDefaults() {
        val catalog = """{"models":[
            {"visibility":"list","slug":"gpt-5-mini","input_modalities":["audio"]}
        ]}"""
        val model = chatGptCatalog(catalog.toByteArray()).single()
        assertEquals(ImageSupport.UNSUPPORTED, ModelProvider.CHATGPT.imageSupport(model.id, model.images))
        val json = """{"data":[
            {"id":"sound","architecture":{"input_modalities":["audio"]}},
            {"id":"clip","architecture":{"input_modalities":["video"]}},
            {"id":"unspecified","architecture":{"input_modalities":[]}},
            {"id":"invalid","architecture":{"input_modalities":[42]}}
        ]}"""
        val entries = parseModelCatalog(json.toByteArray(), ModelProvider.OPENROUTER).associate { it.id to it.images }
        assertEquals(ImageSupport.UNSUPPORTED, entries["sound"])
        assertEquals(ImageSupport.UNSUPPORTED, entries["clip"])
        assertEquals(ImageSupport.UNKNOWN, entries["unspecified"])
        assertEquals(ImageSupport.UNKNOWN, entries["invalid"])
    }

    @Test fun textOnlyCatalogDisablesImageRequestsAtTheTransportBoundary() {
        val config = PlannerConfig("http://127.0.0.1:1/v1", "alias", catalogImages = ImageSupport.UNSUPPORTED)
        val source = ControlScreen("demo", 1, emptyList(), visionSafe = true,
            windowBounds = WindowBounds(0, 0, 400, 800, 0, 900))
        val turn = AgentTurn("Describe this screen", source.forAgent("Home"), emptyList(), emptyList(),
            frame = ScreenFrame(source, TEST_JPEG, android.os.SystemClock.elapsedRealtime()))
        assertEquals(PlannerError.REFUSED, PlannerClient(config).next(turn).error)
    }

    @Test fun conflictingAccountCatalogEntriesCannotEnableScreenshots() {
        val chat = """{"models":[
            {"visibility":"list","slug":"demo","input_modalities":["text","image"]},
            {"visibility":"list","slug":"demo","input_modalities":["text"]}
        ]}"""
        val entry = chatGptCatalog(chat.toByteArray()).single()
        val account = ProviderAccount.chatGpt("test-client", org.json.JSONObject()
            .put("token_type", "Bearer").put("access_token", "synthetic-token")
            .put("scope", "chatgpt.tokens.use.direct").put("expires_in", 3600))
        val provider = ModelProvider.CHATGPT
        val config = PlannerConfig(provider.url, entry.id, provider = provider, account = account, catalogImages = entry.images)
        settings(config, ScreenSharing::class.java) {
            findViewById<CompoundButton>(R.id.agent_screen_access).performClick()
            assertFalse(findViewById<CompoundButton>(R.id.agent_vision).isEnabled)
            assertFalse(agentVision)
        }
    }

    @Test fun manualChangesCannotCarryAnEarlierServersImageDeclaration() {
        val config = PlannerConfig("https://example.test/v1", "alias", "synthetic",
            catalogImages = ImageSupport.UNSUPPORTED)
        for ((field, value) in listOf(R.id.model_url to "https://other.test/v1", R.id.model_token to "other",
            R.id.model_id to "replacement")) {
            settings(config, ModelSettings::class.java) {
                findViewById<EditText>(field).setText(value)
                findViewById<View>(R.id.model_apply).performClick()
                assertEquals(ImageSupport.UNKNOWN, ModelSession.current?.config?.imageSupport)
                assertFalse(agentVision)
            }
        }
    }
}
