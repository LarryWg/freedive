package dev.freedive

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal sealed interface StoredKey {
    data object Missing : StoredKey
    data object Unreadable : StoredKey
    class Found(val token: String) : StoredKey
}

internal interface KeySource {
    fun key(create: Boolean): SecretKey?
    fun delete()
}

private object AndroidKeys : KeySource {
    private const val ALIAS = "freedive_model_key"
    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    override fun key(create: Boolean): SecretKey? {
        (store().getKey(ALIAS, null) as? SecretKey)?.let { return it }
        if (!create) return null
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build())
            generateKey()
        }
    }

    override fun delete() = store().deleteEntry(ALIAS)
}

private val vaultLock = Any()

// One API key, encrypted with a Keystore key and bound to the provider and address it was entered for.
internal class KeyVault(private val file: File, private val keys: KeySource = AndroidKeys) {
    val exists get() = file.exists()

    fun save(provider: ModelProvider, baseUrl: String, token: String): Boolean = synchronized(vaultLock) {
        try {
            val cipher = Cipher.getInstance(CIPHER)
            cipher.init(Cipher.ENCRYPT_MODE, keys.key(true) ?: error("no key"))
            cipher.updateAAD(binding(provider, baseUrl))
            val sealed = cipher.doFinal(token.toByteArray())
            val next = File(file.path + ".new")
            next.writeText(listOf(VERSION, provider.name, baseUrl, encode(cipher.iv), encode(sealed))
                .joinToString("\n"))
            check(next.renameTo(file))
            true
        } catch (_: Exception) {
            forget()
            false
        }
    }

    // A key saved for another provider or address is dropped, never returned.
    fun open(provider: ModelProvider, baseUrl: String): StoredKey = synchronized(vaultLock) {
        if (!file.exists()) return StoredKey.Missing
        try {
            val lines = file.readText().split('\n')
            if (lines.size != 5 || lines[0] != VERSION) return drop(StoredKey.Unreadable)
            if (lines[1] != provider.name || lines[2] != baseUrl) return drop(StoredKey.Missing)
            val key = keys.key(false) ?: return drop(StoredKey.Unreadable)
            val cipher = Cipher.getInstance(CIPHER)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, decode(lines[3])))
            cipher.updateAAD(binding(provider, baseUrl))
            StoredKey.Found(String(cipher.doFinal(decode(lines[4]))))
        } catch (_: Exception) {
            drop(StoredKey.Unreadable)
        }
    }

    fun forget() = synchronized(vaultLock) {
        file.delete()
        File(file.path + ".new").delete()
        try {
            keys.delete()
        } catch (_: Exception) {
        }
    }

    private fun drop(result: StoredKey): StoredKey {
        forget()
        return result
    }

    private fun binding(provider: ModelProvider, baseUrl: String) = "${provider.name}\n$baseUrl".toByteArray()
    private fun encode(bytes: ByteArray) = Base64.getEncoder().encodeToString(bytes)
    private fun decode(text: String) = Base64.getDecoder().decode(text)

    private companion object {
        const val VERSION = "1"
        const val CIPHER = "AES/GCM/NoPadding"
    }
}

internal val Context.keyVault get() = KeyVault(File(applicationContext.noBackupFilesDir, "model_key"))
