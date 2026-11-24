package com.novelai.assistant

import com.novelai.assistant.data.cloud.CloudVaultCrypto
import com.novelai.assistant.data.cloud.CloudVaultEnvelope
import com.novelai.assistant.data.cloud.VaultContents
import com.novelai.assistant.data.cloud.cloudFileId
import com.novelai.assistant.data.cloud.cloudJson
import com.novelai.assistant.data.cloud.mergeVaultContents
import com.novelai.assistant.data.repository.ApiProviderConfig
import com.novelai.assistant.data.repository.ModelRoute
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.security.SecureRandom

class CloudVaultTest {
    @Test
    fun independentDeviceCanRecoverButCiphertextHasNoCredentials() {
        val phrase = CloudVaultCrypto.recoveryCode()
        val data = """{"apiKey":"fixture-sensitive-key","baseUrl":"https://example.com/private"}""".encodeToByteArray()
        val (envelope, initialKey) = CloudVaultCrypto.create(phrase, data)
        val serialized = cloudJson.encodeToString(CloudVaultEnvelope.serializer(), envelope)
        assertFalse(serialized.contains("fixture-sensitive-key"))
        assertFalse(serialized.contains("example.com"))
        assertFalse(serialized.contains(phrase))
        val other = cloudJson.decodeFromString<CloudVaultEnvelope>(serialized)
        val recovered = CloudVaultCrypto.unwrap(other, phrase)
        assertArrayEquals(initialKey, recovered)
        assertArrayEquals(data, CloudVaultCrypto.decrypt(other, recovered))
        assertThrows(IllegalStateException::class.java) {
            CloudVaultCrypto.unwrap(other, "a different high-entropy fixture phrase")
        }
        val replay = CloudVaultCrypto.update(other, recovered, data)
        assertNotEquals(other.encrypted.nonce, replay.encrypted.nonce)
        assertArrayEquals(data, CloudVaultCrypto.decrypt(replay, recovered))
        assertThrows(javax.crypto.AEADBadTagException::class.java) {
            CloudVaultCrypto.decrypt(replay.copy(generation = "wrong-generation"), recovered)
        }
    }

    @Test
    fun autoVaultV2EncryptsWithoutPassphraseAndRejectsTampering() {
        val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val data = """{"providers":[{"id":"p1","apiKey":"secret-auto-key"}]}""".encodeToByteArray()
        val envelope = CloudVaultCrypto.createAuto(key, data)
        assertEquals(2, envelope.version)
        assertNull(envelope.salt)
        assertNull(envelope.wrappedKey)

        val serialized = cloudJson.encodeToString(CloudVaultEnvelope.serializer(), envelope)
        assertFalse(serialized.contains("secret-auto-key"))

        val decoded = cloudJson.decodeFromString<CloudVaultEnvelope>(serialized)
        assertArrayEquals(data, CloudVaultCrypto.decryptAuto(decoded, key))

        val updated = CloudVaultCrypto.updateAuto(decoded, key, "updated-payload".encodeToByteArray())
        assertNotEquals(decoded.encrypted.nonce, updated.encrypted.nonce)
        assertArrayEquals("updated-payload".encodeToByteArray(), CloudVaultCrypto.decryptAuto(updated, key))

        assertThrows(javax.crypto.AEADBadTagException::class.java) {
            CloudVaultCrypto.decryptAuto(updated.copy(generation = "tampered-generation"), key)
        }
        val wrongKey = ByteArray(32).also { SecureRandom().nextBytes(it) }
        assertThrows(javax.crypto.AEADBadTagException::class.java) {
            CloudVaultCrypto.decryptAuto(updated, wrongKey)
        }
    }

    @Test
    fun mergeVaultContentsKeepsBothDevicesUniqueProvidersAndFillsMissingRoutes() {
        val local = VaultContents(
            providers = listOf(
                ApiProviderConfig(id = "a", providerName = "LocalA", baseUrl = "https://a.local", apiKey = "kA2", selectedModel = "mA"),
                ApiProviderConfig(id = "b", providerName = "LocalB", baseUrl = "https://b.local", apiKey = "kB", selectedModel = "mB")
            ),
            routes = mapOf(
                "CONTINUATION" to ModelRoute(providerId = "a", model = "mA"),
                "COMPANION" to ModelRoute()
            )
        )
        val remote = VaultContents(
            providers = listOf(
                ApiProviderConfig(id = "a", providerName = "RemoteA", baseUrl = "https://a.remote", apiKey = "kA1", selectedModel = "mA"),
                ApiProviderConfig(id = "c", providerName = "RemoteC", baseUrl = "https://c.remote", apiKey = "kC", selectedModel = "mC")
            ),
            routes = mapOf(
                "CONTINUATION" to ModelRoute(providerId = "c", model = "mC"),
                "COMPANION" to ModelRoute(providerId = "c", model = "mC")
            )
        )

        val merged = mergeVaultContents(local, remote)
        assertEquals(listOf("a", "b", "c"), merged.providers.map { it.id })
        assertEquals("kA2", merged.providers.first { it.id == "a" }.apiKey)
        assertEquals("kC", merged.providers.first { it.id == "c" }.apiKey)
        assertEquals("a", merged.routes["CONTINUATION"]?.providerId)
        assertEquals("c", merged.routes["COMPANION"]?.providerId)
    }

    @Test
    fun fileIdentityIsPortableAndRespectsChapterBoundaries() {
        assertEquals(cloudFileId(sequenceOf("one\r\ntwo", "three")), cloudFileId(sequenceOf("one\ntwo", "three")))
        assertNotEquals(cloudFileId(sequenceOf("ab", "c")), cloudFileId(sequenceOf("a", "bc")))
    }
}
