package dev.freedive

import android.content.Context
import android.text.InputType
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FormProfileTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val name = "Alex Example"
    private val email = "alex@example.com"
    private val profile = FormProfile(mapOf(ProfileField.NAME to name, ProfileField.EMAIL to email, ProfileField.CITY to ""))

    @After fun forget() = FormProfile.clear(context)

    private fun field(label: String, id: String? = null) = AgentItem(1, label, ControlTarget(
        label, ControlNode("0.1", 1, "android.widget.EditText", id, null), 0, 0, 400, 120,
        editor = true, editable = true
    ))

    @Test fun aPlaceholderBecomesTheSavedValueOnlyOnThePhone() {
        assertEquals(ProfileFill.Value(ProfileField.EMAIL, email), profile.fill("{email}"))
        assertEquals(ProfileFill.Value(ProfileField.NAME, name), profile.fill("{Name}"))
        assertNull(profile.fill("Blue"))
        assertEquals(listOf("{name}", "{email}"), profile.placeholders)
        assertEquals("Hello {name}, write to {email}", profile.redact("Hello alex example, write to $email"))
        assertEquals("Alexandra", profile.redact("Alexandra"))
    }

    @Test fun anUnknownOrEmptyPlaceholderNamesWhatIsMissing() {
        assertEquals(ProfileFill.Unknown("fax"), profile.fill("{fax}"))
        assertEquals(ProfileFill.Empty(ProfileField.CITY), profile.fill("{city}"))
        assertEquals(ProfileFill.Empty(ProfileField.PHONE), FormProfile(emptyMap()).fill("{phone}"))
        assertEquals(ProfileFill.Mixed, profile.fill("{name} {email}"))
        assertEquals(ProfileFill.Mixed, profile.fill("Dear {name}"))
    }

    @Test fun cardBankAndIdNumbersAreNeverStored() {
        assertFalse(FormProfile.accepts(ProfileField.NAME, "4111 1111 1111 1111"))
        assertFalse(FormProfile.accepts(ProfileField.ADDRESS1, "Account 123456789"))
        assertFalse(FormProfile.accepts(ProfileField.PHONE, "4111-1111-1111-1111-11"))
        assertFalse(FormProfile.accepts(ProfileField.CITY, "{email}"))
        assertTrue(FormProfile.accepts(ProfileField.PHONE, "+44 20 7946 0958"))
        assertTrue(FormProfile.accepts(ProfileField.POSTCODE, "SW1A 1AA"))
        assertFalse(FormProfile.save(context, mapOf(ProfileField.NAME to name, ProfileField.ADDRESS2 to "4111111111111111")))
        assertFalse(FormProfile.current.inUse)
        assertTrue(FormProfile.save(context, mapOf(ProfileField.NAME to name, ProfileField.POSTCODE to "SW1A 1AA")))
        assertEquals(name, FormProfile.load(context)[ProfileField.NAME])
        FormProfile.clear(context)
        assertFalse(FormProfile.load(context).inUse)
    }

    @Test fun sensitiveFieldsRefuseProfileValues() {
        for (label in listOf("Password", "Card number", "One-time code", "PIN", "Username", "Search", "Email password")) {
            assertEquals(label, Decision.MANUAL, field(label).profileDecision())
        }
        assertEquals(Decision.MANUAL, field("Code", "otp_input").profileDecision())
        for (label in listOf("Email", "Full name", "City", "Phone number")) {
            assertEquals(label, Decision.REVIEW, field(label).profileDecision())
        }
        val filled = field("Email").let { it.copy(target = it.target.copy(editable = false)) }
        assertEquals(Decision.MISSING, filled.profileDecision())
        // Literal typing into a contact field still needs the person.
        assertEquals(Decision.MANUAL, field("Email").entryDecision("Type $email in Email", email, "Mail", true))
    }

    @Test fun contactFieldsAreReadableOnlyWhileTheProfileIsInUse() {
        assertNull(controlLabel("Email"))
        assertEquals("Email", controlLabel("Email", personal = true))
        assertNull(controlLabel("Password", personal = true))
        assertNull(controlLabel(email, personal = true))
        assertThrows(IllegalArgumentException::class.java) { checkEditorLabels("Email", null, null) }
        checkEditorLabels("Email", "Full name", null, personal = true)
        assertThrows(IllegalArgumentException::class.java) { checkEditorLabels("Password", null, null, personal = true) }
        val mail = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        val secret = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        assertTrue(privateInput(mail))
        assertFalse(privateInput(mail, personal = true))
        assertTrue(privateInput(secret, personal = true))
        assertTrue(privateInput(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD, personal = true))
    }

    @Test fun cameraTextNeverCarriesASavedValue() {
        assertTrue(FormProfile.save(context, mapOf(ProfileField.NAME to name)))
        val boxes = listOf(CameraBox(1, "Parcel for $name", 0f, 0f, 80f, 20f))
        val request = requireNotNull(cameraRequest("Is this for $name?", boxes, null, includePhoto = false, vision = true))
        assertEquals("""{"question":"Is this for {name}?","cameraText":[[1,"Parcel for {name}"]]}""", request.input)
        assertEquals("Parcel for $name", request.shared.single().text)
    }

    @Test fun noRequestBodyContainsASavedValue() {
        assertTrue(FormProfile.save(context, mapOf(ProfileField.NAME to name, ProfileField.EMAIL to email)))
        val screen = ControlScreen("dev.example.form", 4, listOf(
            ControlTarget("Signed in as $name", ControlNode("0.1", 1, "TextView", null, null), 0, 0, 400, 60),
            ControlTarget("Email", ControlNode("0.2", 2, "EditText", null, null), 0, 80, 400, 140, editor = true, editable = true),
            ControlTarget("Continue", ControlNode("0.3", 3, "Button", null, null), 0, 160, 400, 220, clickable = true)
        )).forAgent("Forms")
        assertEquals(3, screen.items.size)
        val turn = AgentTurn(
            "Fill in my email for $name", screen, listOf("Enter “{email}” in Email → text verified", "Saw $name"), emptyList(),
            feedback = "The field shows $email", previous = PreviousExchange("Who am I", "You are $name")
        )
        fun assertClean(body: String) {
            assertFalse(body, body.contains(name, ignoreCase = true))
            assertFalse(body, body.contains(email, ignoreCase = true))
        }
        for (provider in ModelProvider.entries) {
            val body = plannerBody("test", turn.goal, emptyList(), provider = provider, turn = turn).decodeToString()
            assertClean(body)
            assertTrue(body.contains("{email}"))
        }

        // Capture what actually leaves the phone for an agent turn and for a labelled plan.
        val bodies = CopyOnWriteArrayList<String>()
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 8_000
            val reader = thread {
                repeat(2) {
                    server.accept().use { socket ->
                        val input = socket.getInputStream()
                        val head = StringBuilder()
                        while (!head.endsWith("\r\n\r\n")) head.append(input.read().toChar())
                        val length = head.lines().single { it.startsWith("Content-Length:", true) }
                            .substringAfter(':').trim().toInt()
                        bodies += ByteArray(length) { input.read().toByte() }.decodeToString()
                        socket.getOutputStream().write("HTTP/1.1 500 Error\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    }
                }
            }
            val config = PlannerConfig("http://127.0.0.1:${server.localPort}/v1", "test")
            PlannerClient(config).next(turn)
            PlannerClient(config).plan("Tap Continue for $name", listOf("Continue"))
            reader.join(10_000)
        }
        assertEquals(2, bodies.size)
        bodies.forEach(::assertClean)
        assertTrue(bodies[0].contains("{name}"))
    }
}
