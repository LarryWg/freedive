package dev.freedive

import android.graphics.Rect
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VisionFallbackTest {
    private fun row(label: String, left: Int = 0, top: Int = 0, clickable: Boolean = true) =
        ControlTarget(label, ControlNode("0.$left.$top", left + top, "android.view.View", null, null),
            left, top, left + 100, top + 100, clickable = clickable)

    private fun screen(vararg rows: ControlTarget) = ControlScreen("example.sketch", 7, rows.toList(), visionSafe = true)

    private val window = Rect(0, 0, 1000, 2000)
    private fun shade(value: Int) = ByteArray(32 * 32) { value.toByte() }
    private fun picture(value: Int = 80) = ScreenImage("data:image/jpeg;base64,AAAA", window, 1000, 2000, shade(value))
    private val captured = ScreenCapture.Image(picture())

    @Test fun visionIsAFallbackForScreensThatNameTooLittle() {
        assertTrue(screen().needsVision())
        assertTrue(screen(row("Start")).needsVision())
        assertTrue(screen(row("Score", clickable = false), row("Level 3", clickable = false), row("Start")).needsVision())
        assertFalse(screen(row("Start"), row("Options", 200)).needsVision())
        val canvas = (1..3).map { row("", it * 100, 500) }
        assertTrue(screen(row("Start"), row("Options", 200), *canvas.toTypedArray()).needsVision())
        assertFalse(screen(row("Start"), row("Options", 200), row("", 300, 500)).needsVision())
        val hidden = row("Options", 200).copy(available = false)
        assertTrue(screen(row("Start"), hidden).needsVision())
        val field = row("Name", 300).copy(clickable = false, editor = true, editable = true)
        assertFalse(screen(row("Start"), field).needsVision())
    }

    private fun turn(image: ScreenImage?, unlabeled: Boolean) = AgentTurn(
        "Tap the coral circle", screen().forAgent("Sketch"), emptyList(), emptyList(),
        image = image?.data, tapAt = image != null && unlabeled
    )

    private fun JSONArray.userContent() = getJSONObject(1).get("content")
    private fun JSONArray.rules() = getJSONObject(0).getString("content")

    @Test fun anImageNeedsConsentSupportAPrivateSafeScreenAndAReadableWindow() {
        val page = screen()
        assertEquals(VisionGap.OFF, visionGap(page, supported = true, images = false))
        assertNull(captured.imageFor(page, supported = true, images = false))
        assertEquals(VisionGap.UNSUPPORTED, visionGap(page, supported = false, images = true))
        assertNull(captured.imageFor(page, supported = false, images = true))
        assertEquals(VisionGap.PRIVATE, visionGap(page.copy(visionSafe = false), supported = true, images = true))
        assertNull(captured.imageFor(page.copy(visionSafe = false), supported = true, images = true))
        assertNull(captured.imageFor(page.copy(needsUser = true), supported = true, images = true))
        assertEquals(VisionGap.SECURE, visionGap(page, true, true, ScreenCapture.Secure))
        assertNull(ScreenCapture.Secure.imageFor(page, supported = true, images = true))
        assertNull(ScreenCapture.Unavailable.imageFor(page, supported = true, images = true))
        assertEquals(R.string.agent_screenshot_blocked, VisionGap.SECURE.message)

        for (missing in listOf(
            captured.imageFor(page, supported = true, images = false),
            ScreenCapture.Secure.imageFor(page, supported = true, images = true),
            captured.imageFor(page, supported = false, images = true)
        )) {
            for (provider in listOf(ModelProvider.OPENAI, ModelProvider.CHATGPT)) {
                val messages = turn(missing, unlabeled = true).messages(provider)
                assertTrue(messages.userContent() is String)
                assertFalse(messages.toString().contains("image_url") || messages.toString().contains("input_image"))
                assertFalse(messages.rules().contains("tapAt"))
            }
        }
    }

    @Test fun aSharedImageOffersCoordinateTapsOnlyWhenTheTreeIsInsufficient() {
        val image = checkNotNull(captured.imageFor(screen(), supported = true, images = true))
        val sent = turn(image, unlabeled = true).messages(ModelProvider.OPENAI)
        val parts = sent.userContent() as JSONArray
        assertEquals(image.data, parts.getJSONObject(1).getJSONObject("image_url").getString("url"))
        assertTrue(sent.rules().contains("""{"tapAt":[x,y]}"""))
        val labeled = turn(image, unlabeled = false).messages(ModelProvider.CHATGPT)
        assertEquals(image.data, (labeled.userContent() as JSONArray).getJSONObject(1).getString("image_url"))
        assertFalse(labeled.rules().contains("tapAt"))
    }

    @Test fun coordinateTapsParseOnlyAsTwoGridIntegers() {
        assertEquals(AgentAction.TapAt(0, 1000), parseAgentAction("""{"tapAt":[0,1000]}"""))
        assertEquals(AgentAction.TapAt(512, 48), parseAgentAction("""{"tapAt":[512,48]}"""))
        for (bad in listOf(
            """{"tapAt":[1001,4]}""", """{"tapAt":[-1,4]}""", """{"tapAt":[4]}""", """{"tapAt":[4,5,6]}""",
            """{"tapAt":[4.5,5]}""", """{"tapAt":["4","5"]}""", """{"tapAt":[4,5],"continue":true}""",
            """{"tapAt":{"x":4,"y":5}}""", """{"tapAt":[4,5],"tap":1}"""
        )) assertTrue(bad, runCatching { parseAgentAction(bad) }.isFailure)
    }

    @Test fun gridPointsMapIntoTheCapturedWindow() {
        val shifted = ScreenImage("data:image/jpeg;base64,AAAA", Rect(0, 100, 1080, 2400), 1080, 2300, shade(0))
        assertEquals(ScreenPoint(0, 100), shifted.spot(0, 0))
        assertEquals(ScreenPoint(1079, 2399), shifted.spot(1000, 1000))
        assertEquals(ScreenPoint(540, 1250), shifted.spot(500, 500))
        assertNull(shifted.spot(1001, 0))
        assertNull(ScreenImage("data:", Rect(0, 0, 1080, 2400), 540, 1200, shade(0)).spot(10, 10))
    }

    @Test fun aChangedPictureIsNotTheSameScreen() {
        assertTrue(picture(80).sameScreen(picture(100)))
        assertFalse(picture(80).sameScreen(picture(140)))
        val moved = shade(80).also { it[300] = 200.toByte() }
        assertFalse(picture(80).sameScreen(ScreenImage("data:", window, 1000, 2000, moved)))
        assertFalse(picture(80).sameScreen(ScreenImage("data:", Rect(0, 0, 1000, 1999), 1000, 1999, shade(80))))
    }

    @Test fun coordinateTapsStayOffFieldsRiskyControlsAndHiddenAreas() {
        val point = ScreenPoint(150, 550)
        assertEquals(Decision.REVIEW, screen().tapAtDecision(point))
        assertEquals(Decision.REVIEW, screen(row("Play", 100, 500)).tapAtDecision(point))
        assertEquals(Decision.REVIEW, screen(row("Delete", 400, 500)).tapAtDecision(point))
        assertEquals(Decision.MANUAL, screen(row("Delete", 100, 500)).tapAtDecision(point))
        assertEquals(Decision.MANUAL, screen(row("Pay now", 100, 500)).tapAtDecision(point))
        val field = row("Name", 100, 500).copy(clickable = false, editor = true, editable = true)
        assertEquals(Decision.MANUAL, screen(field).tapAtDecision(point))
        val icon = row("", 100, 500)
        assertEquals(Decision.REVIEW, screen(icon).tapAtDecision(point))
        val named = icon.copy(node = icon.node.copy(viewId = "example.sketch:id/btn_delete"))
        assertEquals(Decision.MANUAL, screen(named).tapAtDecision(point))
        assertEquals(Decision.MANUAL, screen(row("Next", 100, 500).copy(available = false)).tapAtDecision(point))
        val opaque = ControlNode("0.1", 1, null, null, null).opaqueRegion(100, 500, 200, 600)
        assertEquals(Decision.MANUAL, screen(opaque).tapAtDecision(point))
        assertEquals(Decision.MANUAL, screen().copy(needsUser = true).tapAtDecision(point))
    }
}
