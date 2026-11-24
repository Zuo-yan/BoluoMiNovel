package com.novelai.assistant

import com.novelai.assistant.data.cloud.CachedBookInventoryRow
import com.novelai.assistant.data.cloud.CloudIdentityProfile
import com.novelai.assistant.data.cloud.CloudProfile
import com.novelai.assistant.data.cloud.CloudReplicaRow
import com.novelai.assistant.data.cloud.CloudVaultSyncState
import com.novelai.assistant.data.cloud.LocalBookInventoryRow
import com.novelai.assistant.data.cloud.LocalSourceBookRow
import com.novelai.assistant.data.cloud.SyncItemState
import com.novelai.assistant.data.cloud.classifyPortableKeys
import com.novelai.assistant.data.cloud.resolveCloudProfile
import com.novelai.assistant.data.cloud.summarizeLocalOnlyCategories
import com.novelai.assistant.data.cloud.summarizePortableCategories
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudAccountAndInventoryTest {

    @Test
    fun resolveCloudProfileAllowsSwitchingBetweenLinkedProvidersAndFallsBackSafely() {
        assertNull(resolveCloudProfile(null, emptyMap(), "microsoft"))

        val profile = CloudProfile(
            name = "Google User",
            provider = "google",
            avatar = true,
            linked = listOf("google", "microsoft"),
            profiles = listOf(
                CloudIdentityProfile("google", "Google User", avatar = true),
                CloudIdentityProfile("microsoft", "Microsoft User", avatar = false)
            )
        )

        val defaultResolved = resolveCloudProfile(profile, emptyMap(), null)!!
        assertEquals("google", defaultResolved.displayProvider)
        assertEquals("Google User", defaultResolved.displayName)
        assertTrue(defaultResolved.hasAvatar)

        val switchedToMs = resolveCloudProfile(profile, emptyMap(), "microsoft")!!
        assertEquals("microsoft", switchedToMs.displayProvider)
        assertEquals("Microsoft User", switchedToMs.displayName)
        assertFalse(switchedToMs.hasAvatar)

        val unlinkedFallback = resolveCloudProfile(
            profile.copy(linked = listOf("google"), profiles = listOf(CloudIdentityProfile("google", "Google User", true))),
            emptyMap(),
            "microsoft"
        )!!
        assertEquals("google", unlinkedFallback.displayProvider)
        assertEquals("Google User", unlinkedFallback.displayName)
    }

    @Test
    fun inventoryDistinguishesSyncedPendingAndLocalOnlyItems() {
        val syncedBookJson = JsonObject(mapOf("title" to JsonPrimitive("书A")))
        val pendingChapterJson = JsonObject(mapOf("title" to JsonPrimitive("第9章")))

        val localValues = mapOf(
            "book/sf:101" to syncedBookJson,
            "progress/sf:101" to JsonObject(mapOf("index" to JsonPrimitive(3))),
            "chapter/ai-1" to pendingChapterJson
        )
        val baseline = mapOf(
            "book/sf:101" to CloudReplicaRow(
                key = "book/sf:101",
                revision = 10,
                stamp = 100,
                cloudValue = syncedBookJson.toString(),
                localValue = syncedBookJson.toString()
            ),
            "progress/sf:101" to CloudReplicaRow(
                key = "progress/sf:101",
                revision = 11,
                stamp = 110,
                cloudValue = JsonObject(mapOf("index" to JsonPrimitive(3))).toString(),
                localValue = JsonObject(mapOf("index" to JsonPrimitive(3))).toString()
            )
        )

        val classified = classifyPortableKeys(localValues, baseline, setOf("chapter/ai-1"))
        assertEquals(false, classified["book/sf:101"])
        assertEquals(false, classified["progress/sf:101"])
        assertEquals(true, classified["chapter/ai-1"])

        val portable = summarizePortableCategories(
            keyPendingMap = classified,
            syncing = false,
            vaultState = CloudVaultSyncState.SYNCED,
            vaultPending = false,
            providerCount = 2,
            routeCount = 3,
            shelfBookRows = listOf(
                LocalBookInventoryRow("sf:101", "sf:101", "测试云书", "BOLUOBAO", inBookshelf = true)
            )
        )
        val bookshelf = portable.first { it.id == "bookshelf" }
        assertEquals(SyncItemState.SYNCED, bookshelf.state)
        assertEquals(1, bookshelf.syncedCount)
        assertEquals(0, bookshelf.pendingCount)
        assertEquals("测试云书", bookshelf.bookDetails.single().title)
        assertEquals(SyncItemState.SYNCED, bookshelf.bookDetails.single().state)

        val chapters = portable.first { it.id == "ai_chapters" }
        assertEquals(SyncItemState.PENDING, chapters.state)
        assertEquals(1, chapters.pendingCount)

        val vaultCat = portable.first { it.id == "vault" }
        assertEquals(SyncItemState.SYNCED, vaultCat.state)
        assertEquals(5, vaultCat.syncedCount)

        val localOnly = summarizeLocalOnlyCategories(
            cachedBooks = listOf(CachedBookInventoryRow("测试云书", 18)),
            localSourceBooks = listOf(LocalSourceBookRow("本地TXT", "LOCAL_TXT", 120)),
            localReferenceFileCount = 2,
            sfAccountName = "SF读者",
            sfHasSession = true
        )
        assertEquals(18, localOnly.first { it.id == "cached_chapters" }.totalCount)
        assertEquals(3, localOnly.first { it.id == "local_books" }.totalCount)
        assertEquals(1, localOnly.first { it.id == "sf_session" }.totalCount)
        assertTrue(localOnly.all { it.state == SyncItemState.LOCAL_ONLY })
    }
}
