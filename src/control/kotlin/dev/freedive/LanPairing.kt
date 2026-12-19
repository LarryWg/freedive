package dev.freedive

import android.annotation.SuppressLint
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Base64
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

// Written by tools/pair.py. The token and certificate fingerprint are 32 bytes each.
internal class PairingCode private constructor(val host: String, val port: Int, val pin: ByteArray, val token: String) {
    val baseUrl get() = "https://$host:$port/v1"

    fun config(model: String, noThinking: Boolean = false) =
        PlannerConfig(baseUrl, model, token, noThinking, ModelProvider.PAIRED, pin = pin)

    fun text() = PREFIX + "$host:$port:${encode(pin)}:$token"

    override fun toString() = "PairingCode($host:$port)"

    sealed interface Result
    object Malformed : Result
    object PublicAddress : Result
    class Paired(val code: PairingCode) : Result

    companion object {
        const val PREFIX = "freedive-pair:1:"

        fun read(text: String): Result {
            val trimmed = text.trim()
            if (!trimmed.startsWith(PREFIX)) return Malformed
            val fields = trimmed.removePrefix(PREFIX).split(':')
            if (fields.size != 4) return Malformed
            val (host, port, pin, token) = fields
            if (ipv4(host) == null) return Malformed
            val number = port.takeIf { it.length in 1..5 && it.all { c -> c in '0'..'9' } && !it.startsWith('0') }
                ?.toInt()?.takeIf { it in 1..65535 } ?: return Malformed
            val fingerprint = secret(pin) ?: return Malformed
            if (secret(token) == null) return Malformed
            if (!privateAddress(host)) return PublicAddress
            return Paired(PairingCode(host, number, fingerprint, token))
        }

        fun of(config: PlannerConfig): PairingCode? {
            val pin = config.pin?.takeIf { config.isValid } ?: return null
            val uri = java.net.URI(config.baseUrl)
            return (read(PREFIX + "${uri.host}:${uri.port}:${encode(pin)}:${config.token}") as? Paired)?.code
        }

        private fun encode(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

        private fun secret(text: String): ByteArray? {
            if (text.length != 43 || !text.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it in "-_" }) {
                return null
            }
            val bytes = Base64.getUrlDecoder().decode(text)
            return bytes.takeIf { it.size == 32 && encode(it) == text }
        }
    }
}

private fun ipv4(host: String): List<Int>? {
    val parts = host.split('.')
    if (parts.size != 4) return null
    return parts.map { part ->
        if (part.length !in 1..3 || !part.all { it in '0'..'9' } || part.length > 1 && part[0] == '0') return null
        part.toInt().takeIf { it <= 255 } ?: return null
    }
}

// Home and office networks, link-local addresses and Tailscale-style 100.64.0.0/10.
internal fun privateAddress(host: String): Boolean {
    val (a, b) = ipv4(host) ?: return false
    return a == 10 || a == 172 && b in 16..31 || a == 192 && b == 168 || a == 169 && b == 254 ||
        a == 100 && b in 64..127
}

internal class PinMismatch : CertificateException("Certificate does not match the pairing code")

internal fun Throwable.pinMismatch(): Boolean =
    generateSequence(this) { it.cause }.take(8).any { it is PinMismatch || it.suppressed.any(Throwable::pinMismatch) }

// Trust only the paired certificate. Its fingerprint stands in for a certificate authority.
@SuppressLint("CustomX509TrustManager")
internal class PinnedTrust(private val pin: ByteArray) : X509TrustManager {
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val leaf = chain?.firstOrNull() ?: throw PinMismatch()
        val digest = MessageDigest.getInstance("SHA-256").digest(leaf.encoded)
        if (!MessageDigest.isEqual(digest, pin)) throw PinMismatch()
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
        throw CertificateException("Client certificates are not accepted")

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

    fun socketFactory(): SSLSocketFactory =
        SSLContext.getInstance("TLS").apply { init(null, arrayOf(this@PinnedTrust), null) }.socketFactory
}
