package dev.freedive

import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLException
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.BufferedSink
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class LanPairingTest {
    // Same synthetic code as tools/test_pair.py.
    private val sample = "freedive-pair:1:192.168.1.20:8443:AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8:" +
        "ICEiIyQlJicoKSorLC0uLzAxMjM0NTY3ODk6Ozw9Pj8"
    private val token = "ICEiIyQlJicoKSorLC0uLzAxMjM0NTY3ODk6Ozw9Pj8"

    private fun paired(text: String) = (PairingCode.read(text) as PairingCode.Paired).code

    @Test fun readsTheCodeThatPairPyPrints() {
        val code = paired("  $sample\n")
        assertEquals("192.168.1.20", code.host)
        assertEquals(8443, code.port)
        assertArrayEquals(ByteArray(32) { it.toByte() }, code.pin)
        assertEquals(sample, code.text())
        assertFalse(code.toString().contains(token))
        val config = code.config("demo-model")
        assertTrue(config.isValid)
        assertEquals("https://192.168.1.20:8443/v1/chat/completions", config.endpoint.toString())
        assertEquals(sample, PairingCode.of(config)?.text())
        assertNull(PairingCode.of(PlannerConfig("https://192.168.1.20:8443/v1", "demo-model", token)))
    }

    @Test fun acceptsOnlyPrivateAddresses() {
        for (host in listOf("10.0.0.2", "172.16.0.1", "172.31.255.254", "192.168.0.10", "169.254.3.4",
            "100.64.0.5", "100.127.255.1")) {
            assertTrue(host, privateAddress(host))
            assertTrue(host, PairingCode.read(sample.replace("192.168.1.20", host)) is PairingCode.Paired)
        }
        for (host in listOf("8.8.8.8", "203.0.113.9", "100.63.255.1", "100.128.0.1", "172.15.0.1",
            "172.32.0.1", "127.0.0.1", "0.0.0.0", "255.255.255.255", "192.169.0.1")) {
            assertFalse(host, privateAddress(host))
            assertSame(host, PairingCode.PublicAddress, PairingCode.read(sample.replace("192.168.1.20", host)))
        }
    }

    @Test fun refusesMalformedCodes() {
        for (text in listOf(
            "", "freedive-pair:1:", sample.replace("pair:1:", "pair:2:"), sample.uppercase(), "$sample:extra",
            sample.substringBeforeLast(':'), sample.dropLast(1), sample.dropLast(1) + "=", sample + "A",
            sample.replace("192.168.1.20", "192.168.01.20"), sample.replace("192.168.1.20", "192.168.1"),
            sample.replace("192.168.1.20", "192.168.1.256"), sample.replace("192.168.1.20", "router.local"),
            sample.replace("192.168.1.20", "[fd00::1]"), sample.replace(":8443:", ":0:"),
            sample.replace(":8443:", ":65536:"), sample.replace(":8443:", ":08443:"), sample.replace(":8443:", "::"),
            sample.replace("AAEC", "AA+C"), sample.replace("AAEC", "AA C"), sample.replace(token, token.dropLast(1) + "_"),
            sample.replace("192", "١٩٢")
        )) assertSame(text, PairingCode.Malformed, PairingCode.read(text))
    }

    @Test fun pairedConfigsNeedAPinAPrivateHttpsAddressAndAToken() {
        val pin = ByteArray(32)
        fun config(url: String, key: String = token, provider: ModelProvider = ModelProvider.PAIRED, pinned: ByteArray? = pin) =
            PlannerConfig(url, "demo-model", key, provider = provider, pin = pinned)
        assertTrue(config("https://10.0.0.2:8443/v1").isValid)
        for (invalid in listOf(
            config("https://10.0.0.2:8443/v1", pinned = null), config("https://10.0.0.2:8443/v1", pinned = ByteArray(16)),
            config("https://10.0.0.2:8443/v1", key = ""), config("http://10.0.0.2:8443/v1"),
            config("https://203.0.113.9:8443/v1"), config("https://10.0.0.2/v1"), config("https://10.0.0.2:8443/x/v1"),
            config("https://example.org:8443/v1"), config("https://10.0.0.2:8443/v1", provider = ModelProvider.CUSTOM),
            config("http://127.0.0.1:8080/v1", key = "", provider = ModelProvider.CUSTOM)
        )) assertFalse(invalid.baseUrl, invalid.isValid)
        assertTrue(config("http://127.0.0.1:8080/v1", key = "", provider = ModelProvider.CUSTOM, pinned = null).isValid)
        assertFalse(ModelProvider.PAIRED.isRealtime("realtime/demo"))
    }

    private val trusted = HeldCertificate.Builder().commonName("Freedive pairing").build()
    private val other = HeldCertificate.Builder().commonName("Freedive pairing").build()
    private val pin = MessageDigest.getInstance("SHA-256").digest(trusted.certificate.encoded)

    private class Server(certificate: HeldCertificate) : AutoCloseable {
        val received = ByteArrayOutputStream()
        @Volatile var handshake: Exception? = null
        private val socket = HandshakeCertificates.Builder().heldCertificate(certificate).build().sslContext()
            .serverSocketFactory.createServerSocket(0, 1, InetAddress.getByName("127.0.0.1")) as SSLServerSocket
        val port get() = socket.localPort
        private val worker = thread {
            try {
                (socket.accept() as SSLSocket).use { client ->
                    client.soTimeout = 5_000
                    client.startHandshake()
                    val input = client.inputStream
                    val chunk = ByteArray(4096)
                    while (!received.toString().contains("synthetic-body")) {
                        val count = input.read(chunk)
                        if (count < 0) break
                        received.write(chunk, 0, count)
                    }
                    client.outputStream.write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok".toByteArray())
                }
            } catch (failure: Exception) {
                handshake = failure
            }
        }

        override fun close() {
            socket.close()
            worker.join(5_000)
        }
    }

    private fun request(port: Int, written: AtomicBoolean) = Request.Builder()
        .url("https://127.0.0.1:$port/v1/chat/completions")
        .header("Authorization", "Bearer $token")
        .post(object : RequestBody() {
            override fun contentType() = "application/json".toMediaType()
            override fun writeTo(sink: BufferedSink) {
                written.set(true)
                sink.writeUtf8("""{"model":"synthetic-body"}""")
            }
        })
        .build()

    @Test fun pinnedCertificateConnects() {
        Server(trusted).use { server ->
            val written = AtomicBoolean()
            ModelTransport().use { transport ->
                transport.call(request(server.port, written), ModelProvider.PAIRED, pin).execute().use { response ->
                    assertEquals(200, response.code)
                    assertEquals("ok", response.body.string())
                }
            }
            assertTrue(written.get())
            assertTrue(server.received.toString().contains("Authorization: Bearer $token"))
        }
    }

    @Test fun otherCertificateIsRefusedBeforeAnythingIsSent() {
        Server(other).use { server ->
            val written = AtomicBoolean()
            ModelTransport().use { transport ->
                try {
                    transport.call(request(server.port, written), ModelProvider.PAIRED, pin).execute()
                    fail("connected to a certificate that does not match the pin")
                } catch (failure: SSLException) {
                    assertTrue(failure.pinMismatch())
                }
            }
            server.close()
            assertFalse(written.get())
            assertEquals(0, server.received.size())
            assertTrue(server.handshake != null)
        }
    }

    @Test fun pinnedTransportsRefuseOtherConnections() {
        ModelTransport().use { transport ->
            val pinned = Request.Builder().url("https://10.0.0.2:8443/v1/models").build()
            transport.call(pinned, ModelProvider.PAIRED, pin).cancel()
            for ((request, key) in listOf(pinned to null, pinned to ByteArray(32))) {
                try {
                    transport.call(request, ModelProvider.PAIRED, key)
                    fail()
                } catch (failure: ProviderFailure) {
                    assertEquals(PlannerError.INVALID_INPUT, failure.reason)
                }
            }
        }
        ModelTransport().use { transport ->
            try {
                transport.call(Request.Builder().url("http://10.0.0.2:8443/v1/models").build(), ModelProvider.PAIRED, pin)
                fail()
            } catch (failure: ProviderFailure) {
                assertEquals(PlannerError.INVALID_INPUT, failure.reason)
            }
        }
    }
}
