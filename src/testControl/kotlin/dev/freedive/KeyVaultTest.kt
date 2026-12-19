package dev.freedive

import java.io.File
import java.nio.file.Files
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

internal class TestKeys : KeySource {
    var key: SecretKey? = null
    var broken = false
    override fun key(create: Boolean): SecretKey? {
        if (broken) throw IllegalStateException("keystore unavailable")
        if (key == null && create) key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        return key
    }
    override fun delete() {
        key = null
    }
}

class KeyVaultTest {
    private val dir = Files.createTempDirectory("vault").toFile()
    private val file = File(dir, "model_key")
    private val keys = TestKeys()
    private val vault = KeyVault(file, keys)
    private val first = "https://first.example/v1"

    @After fun cleanUp() {
        dir.deleteRecursively()
    }

    @Test fun aSavedKeyIsEncryptedAndReused() {
        assertTrue(vault.save(ModelProvider.CUSTOM, first, "sk-test-123"))
        assertFalse(file.readText().contains("sk-test-123"))
        assertEquals("sk-test-123", (vault.open(ModelProvider.CUSTOM, first) as StoredKey.Found).token)
        assertEquals("sk-test-123", (vault.open(ModelProvider.CUSTOM, first) as StoredKey.Found).token)
    }

    @Test fun anotherHostOrProviderNeverGetsTheKey() {
        vault.save(ModelProvider.CUSTOM, first, "sk-test-123")
        assertEquals(StoredKey.Missing, vault.open(ModelProvider.CUSTOM, "https://other.example/v1"))
        assertFalse(file.exists())
        assertNull(keys.key)

        vault.save(ModelProvider.OPENAI, ModelProvider.OPENAI.url, "sk-test-123")
        assertEquals(StoredKey.Missing, vault.open(ModelProvider.DEEPSEEK, ModelProvider.OPENAI.url))
        assertFalse(file.exists())
    }

    @Test fun aRewrittenAddressFailsToDecrypt() {
        vault.save(ModelProvider.CUSTOM, first, "sk-test-123")
        file.writeText(file.readText().replace(first, "https://other.example/v1"))
        assertEquals(StoredKey.Unreadable, vault.open(ModelProvider.CUSTOM, "https://other.example/v1"))
        assertFalse(file.exists())
    }

    @Test fun aMissingKeystoreKeyDropsTheStoredKey() {
        vault.save(ModelProvider.CUSTOM, first, "sk-test-123")
        keys.key = null
        assertEquals(StoredKey.Unreadable, vault.open(ModelProvider.CUSTOM, first))
        assertFalse(file.exists())
        assertEquals(StoredKey.Missing, vault.open(ModelProvider.CUSTOM, first))
    }

    @Test fun aReplacedKeystoreKeyOrDamagedFileIsUnreadable() {
        vault.save(ModelProvider.CUSTOM, first, "sk-test-123")
        keys.key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        assertEquals(StoredKey.Unreadable, vault.open(ModelProvider.CUSTOM, first))

        for (damage in listOf<(String) -> String>({ it.dropLast(4) + "AAAA" }, { "2" + it.drop(1) }, { "" },
            { it.lines().take(3).joinToString("\n") }, { it.replaceAfterLast('\n', "%%%") })) {
            vault.save(ModelProvider.CUSTOM, first, "sk-test-123")
            file.writeText(damage(file.readText()))
            assertEquals(StoredKey.Unreadable, vault.open(ModelProvider.CUSTOM, first))
            assertFalse(file.exists())
        }
    }

    @Test fun aKeystoreFailureNeverThrows() {
        keys.broken = true
        assertFalse(vault.save(ModelProvider.CUSTOM, first, "sk-test-123"))
        assertFalse(file.exists())
        file.writeText("1\nCUSTOM\n$first\nAAAA\nAAAA")
        assertEquals(StoredKey.Unreadable, vault.open(ModelProvider.CUSTOM, first))
        assertFalse(file.exists())
    }

    @Test fun forgetDeletesTheFileAndKeystoreKey() {
        vault.save(ModelProvider.CUSTOM, first, "sk-test-123")
        vault.forget()
        assertFalse(file.exists())
        assertNull(keys.key)
        assertEquals(StoredKey.Missing, vault.open(ModelProvider.CUSTOM, first))
    }
}
