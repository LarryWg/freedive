package dev.freedive

import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.view.View
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inspector.WindowInspector
import androidx.core.content.edit
import androidx.test.uiautomator.By
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

// The provider replies over loopback. Every user turn goes through the real chat surface.
class ChatJourneyTest : SessionFixture(classic = false) {
    @Test fun dictationPreservesTheDraftAndWaitsForSend() {
        val settings = context.getSharedPreferences("freedive.chat", Context.MODE_PRIVATE)
        val before = settings.getBoolean("chatOnly", false)
        val host = inst.afterPipSetup(inst.startActivitySync(Intent(context, ControlActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))) as ControlActivity
        val inputs = LinkedBlockingQueue<VoiceInput.Listener>()
        fun source() = LocalVoice(context::getString) {
            object : VoiceInput {
                override fun listen(listener: VoiceInput.Listener, languageTag: String?) {
                    val stop = host.findViewById<View>(R.id.pill_stop)
                    check(stop.isShown && stop.getGlobalVisibleRect(Rect()))
                    inputs.add(listener)
                }
                override fun cancel() = Unit
                override fun destroy() = Unit
            }
        }
        try {
            host.awaitCommandFocus()
            visible("chat_mode_only").click()
            visible("model_prompt").text = "Tell me about"
            main {
                host.listen(source())
                host.findViewById<View>(R.id.pill_stop).performClick()
                host.listen(source())
            }
            val first = checkNotNull(inputs.poll(5, TimeUnit.SECONDS))
            main { first.partial("the river") }
            shows(view("pill_message").text("the river"))
            visible("pill_stop").whileHeld { shows(view("model_prompt").text("Tell me about")) }
            main {
                first.result("the wrong place")
                host.listen(source())
            }
            val next = checkNotNull(inputs.poll(5, TimeUnit.SECONDS))
            main {
                next.partial("the ocean")
                next.processing()
                next.result("the ocean")
            }
            shows(view("model_prompt").text("Tell me about the ocean"))
            shows(view("model_ask").enabled(true))
            assertFalse(device.hasObject(view("pill_stop")))
            assertTrue(inputs.isEmpty())
            assertEquals(0, ModelSession.current?.requests)
        } finally {
            main {
                settings.edit { putBoolean("chatOnly", before) }
                host.finish()
            }
        }
    }

    private fun turn(goal: String, action: String) {
        visible("model_prompt").text = goal
        visible("model_ask").click()
        request(goal, false).use {
            assertFalse(receivedImage)
            assertFalse(lastRequest.has("screen"))
            it.reply(action)
        }
    }

    @Test fun floatingChatShortcutNeverForwardsAnUnsubmittedDraft() {
        main { check(service.showHandle()) }
        val resting = visible("pip_redirect_input").visibleBounds
        assertFalse(device.hasObject(view("chat_open")))
        assertFalse(device.hasObject(view("screen_options")))
        visible("screen_voice")
        visible("control_handle").click()
        shows(view("screen_text").enabled(true))
        shows(view("screen_voice").enabled(true))
        visible("chat_open")
        visible("screen_options")
        val editor = visible("screen_text").visibleBounds
        assertTrue(resting.width() < editor.width())
        capture("capsule")
        visible("screen_text").click()
        visible("screen_text").text = "Which trail is shorter?"
        shows(view("screen_submit"))
        assertFalse(device.hasObject(view("chat_open")))
        visible("screen_options")
        assertFalse(device.hasObject(view("screen_voice")))
        assertTrue(visible("screen_text").visibleBounds.width() > editor.width())
        capture("typing")
        visible("screen_text").clear()
        shows(view("chat_open").enabled(true))
        assertFalse(device.hasObject(view("screen_submit")))
        visible("chat_open").click()
        shows(view("model_prompt"))
        assertFalse(device.hasObject(view("screen_panel")))
        main {
            assertEquals(0, ModelSession.current?.requests)
            assertFalse(ChatTasks.active)
        }
    }

    @Test fun holdingIdlePipRevealsTheAppAndATapRestoresTheBar() {
        main { check(service.showHandle()) }
        val pip = visible("control_handle")
        val resting = visible("pip_redirect_input").visibleBounds
        val dock = pip.visibleBounds
        pip.longClick()
        assertTrue(device.wait({ !it.hasObject(view("pip_redirect_input")) }, 3000))
        assertFalse(device.hasObject(view("screen_panel")))
        assertEquals(dock, visible("control_handle").visibleBounds)
        visible("control_handle").click()
        assertEquals(resting, visible("pip_redirect_input").visibleBounds)
        visible("screen_voice")
        main { assertEquals(0, ModelSession.current?.requests) }
    }

    @Test fun movingPipNearTheBottomKeepsTheDraftAboveTheKeyboard() {
        assumeTrue(device.executeShellCommand("settings get secure show_ime_with_hard_keyboard").trim() == "1")
        main { check(service.showHandle()) }
        val pip = visible("control_handle").visibleCenter
        val x = service.anchorX
        val y = service.anchorY
        val area = service.area
        try {
            device.swipe(pip.x, pip.y, pip.x, area.bottom - service.size, 25)
            assertTrue(waitUntil(3000) { service.anchorY > area.height() * .65 })
            val resting = visible("pip_redirect_input").visibleBounds
            visible("pip_redirect_input").click()
            service.awaitKeyboard(true)
            val draft = "What is the difference between a timer and a stopwatch and when should I use each one?"
            visible("pip_redirect_input").text = draft
            val keyboard = checkNotNull(waitFor(3000) {
                service.withWindows { windows ->
                    windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
                        ?.let { Rect().also(it::getBoundsInScreen) }
                }?.takeIf { !it.isEmpty }
            })
            assertTrue(device.wait({
                val field = it.findObject(view("pip_redirect_input"))?.visibleBounds
                val action = it.findObject(view("pip_redirect_send"))?.visibleBounds
                val dock = it.findObject(view("control_handle"))?.visibleBounds
                field != null && action != null && dock != null && field.height() > resting.height() &&
                    field.bottom < keyboard.top && action.bottom < keyboard.top && dock.bottom < keyboard.top &&
                    !Rect.intersects(dock, action) && !Rect.intersects(dock, field)
            }, 4000))
            assertFalse(device.hasObject(view("screen_voice")))
            assertFalse(device.hasObject(view("screen_options")))
            device.pressBack()
            service.awaitKeyboard(false)
            shows(view("pip_redirect_input").text(draft))
            assertTrue(waitUntil(3000) {
                val bounds = service.composerBounds ?: return@waitUntil false
                bounds.top == minOf(resting.top, area.bottom - bounds.height()) &&
                    bounds.contains(resting.centerX(), resting.centerY())
            })
            device.pressBack()
            shows(view("pip_redirect_input").focused(false))
            assertEquals(resting, visible("pip_redirect_input").visibleBounds)
            assertFalse(device.hasObject(view("pip_redirect_send")))
            visible("control_handle").click()
            shows(view("screen_text").enabled(true))
            visible("screen_text").click()
            service.awaitKeyboard(true)
            visible("screen_text").text = draft
            assertTrue(device.wait({
                val field = it.findObject(view("screen_text"))?.visibleBounds
                val send = it.findObject(view("screen_submit"))?.visibleBounds
                field != null && send != null && field.height() > resting.height() &&
                    field.bottom < keyboard.top && send.bottom < keyboard.top
            }, 4000))
            main { assertEquals(0, ModelSession.current?.requests) }
        } finally {
            main {
                WindowInspector.getGlobalWindowViews().firstNotNullOfOrNull {
                    it.findViewById<PipButton>(R.id.control_handle)
                }?.move?.invoke(x - service.anchorX, y - service.anchorY)
                service.hide()
            }
        }
    }

    @Test fun followUpHistoryAndTemporaryModeStaySeparateFromPhoneControl() {
        val settings = context.getSharedPreferences("freedive.chat", Context.MODE_PRIVATE)
        val before = settings.getBoolean("chatOnly", false)
        val host = inst.startActivitySync(Intent(context, ControlActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        host.awaitCommandFocus()
        val question = "What makes the sea glow at night?"
        val answer = "Tiny organisms can produce light when the water moves. It’s called bioluminescence."
        val second = "Can I see it from shore?"
        val reply = "Yes. Try a dark stretch of beach on a moonless night and watch the edges of the waves."
        val temporary = "Tell me something about tide pools."
        try {
            visible("chat_new").click()
            visible("chat_mode_only").click()
            shows(By.text(context.getString(R.string.chat_welcome)))
            capture("fresh")
            turn(question, """{"answer":"$answer"}""")
            shows(By.text(answer))
            assertFalse(lastRequest.has("conversation"))
            turn(second, """{"answer":"$reply"}""")
            shows(By.text(reply))
            assertEquals(answer, lastRequest.getJSONArray("conversation").getJSONObject(0).getString("pip"))
            capture("thread")
            main {
                ModelSession.current = ModelSession(
                    PlannerConfig("http://127.0.0.1:${server.localPort}/v1", "new-model"), null)
            }
            turn("Can you open the calendar?", """{"open":"Calendar"}""")
            shows(By.text(context.getString(R.string.chat_hint_action)))
            assertFalse(lastRequest.has("conversation"))
            main { assertFalse(ChatTasks.active) }
            visible("chat_new").click()
            shows(By.text(context.getString(R.string.chat_welcome)))
            visible("chat_menu").click()
            shows(By.textStartsWith("What makes the sea"))
            capture("drawer")
            visible("chat_search").text = "moonless"
            shows(By.textStartsWith("What makes the sea"))
            device.findObject(By.textStartsWith("What makes the sea")).click()
            shows(By.text(reply))
            visible("chat_menu").click()
            shows(By.text(context.getString(R.string.chat_private)))
            device.findObject(By.text(context.getString(R.string.chat_private))).click()
            turn(temporary, """{"answer":"Sea stars use hundreds of tube feet to move."}""")
            shows(By.textStartsWith("Sea stars use"))
            assertFalse(lastRequest.has("conversation"))
            main {
                assertTrue(ChatTasks.privateMode)
                assertFalse(ChatTasks.history.any { it.messages.any { row -> row.question == temporary } })
            }
            visible("chat_new").click()
            shows(By.text(context.getString(R.string.chat_welcome)))
            assertFalse(device.hasObject(view("chat_private")))
            main {
                assertFalse(ChatTasks.privateMode)
                assertTrue(ChatTasks.messages.isEmpty())
            }
        } finally {
            main {
                ChatTasks.history.firstOrNull { it.title == question }?.let { ChatTasks.delete(it.id) }
                ChatTasks.select()
                settings.edit { putBoolean("chatOnly", before) }
                host.finish()
            }
        }
    }

    @Test fun watchReturnsTheVerifiedSearchToItsConversation() = withSearchFixture {
        val prefs = context.getSharedPreferences("freedive.chat", Context.MODE_PRIVATE)
        val before = prefs.getBoolean("chatOnly", false)
        val workspace = context.pipWorkspace
        val launch = Intent(context, ControlActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val goal = "Search Meadow Index for birch"
        try {
            inst.startActivitySync(launch).awaitCommandFocus()
            visible("chat_new").click()
            visible("chat_mode_watch").click()
            visible("model_prompt").text = goal
            visible("model_ask").click()
            request(goal, false).use {
                it.reply("""{"tool":"do","mode":"act","open":"Meadow Index","search":"birch","resultsOnly":true}""")
            }
            request(goal, false).use {
                val rows = lastRequest.getJSONArray("screen")
                fun ref(label: String) = (0 until rows.length()).map(rows::getJSONArray)
                    .single { row -> row.getString(1).equals(label, true) }.getInt(0)
                val proof = listOf(ref("Search results for birch"), ref("birch grove"))
                it.reply("""{"tool":"finish","done":"Results visible","proof":$proof}""")
            }
            shows(By.text("birch grove"))
            shows(view("agent_state").text(context.getString(R.string.agent_done)))
            main { service.hide() }
            inst.startActivitySync(launch).awaitCommandFocus()
            shows(By.text(context.getString(R.string.agent_results, "birch")))
            visible("chat_steps").click()
            shows(By.text(context.getString(R.string.chat_collapse)))
            capture("task")
            main { assertEquals(ExchangeStatus.COMPLETE, ChatTasks.messages.single().status) }
        } finally {
            main {
                service.hide()
                ChatTasks.history.firstOrNull { it.title == goal }?.let { ChatTasks.delete(it.id) }
                prefs.edit { putBoolean("chatOnly", before) }
                context.pipWorkspace = workspace
            }
        }
    }
}
