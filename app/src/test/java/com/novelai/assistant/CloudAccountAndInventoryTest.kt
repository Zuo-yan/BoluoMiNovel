package com.novelai.assistant

import com.novelai.assistant.data.cloud.CLOUD_ACCOUNT_SWITCH_RESET_TABLES
import com.novelai.assistant.data.cloud.CachedBookInventoryRow
import com.novelai.assistant.data.cloud.CloudAccount
import com.novelai.assistant.data.cloud.CloudApi
import com.novelai.assistant.data.cloud.CloudCredentialStore
import com.novelai.assistant.data.cloud.CloudIdentityProfile
import com.novelai.assistant.data.cloud.CloudProfile
import com.novelai.assistant.data.cloud.CloudProfilePreferenceStore
import com.novelai.assistant.data.cloud.CloudReplicaRow
import com.novelai.assistant.data.cloud.CloudResponseException
import com.novelai.assistant.data.cloud.CloudSyncHistoryChecker
import com.novelai.assistant.data.cloud.CloudVaultSyncState
import com.novelai.assistant.data.cloud.LocalBookInventoryRow
import com.novelai.assistant.data.cloud.LocalSourceBookRow
import com.novelai.assistant.data.cloud.SyncItemState
import com.novelai.assistant.data.cloud.classifyPortableKeys
import com.novelai.assistant.data.cloud.cloudJson
import com.novelai.assistant.data.cloud.mapCloudErrorMessage
import com.novelai.assistant.data.cloud.parseCloudErrorCode
import com.novelai.assistant.data.cloud.resetCloudSyncTables
import com.novelai.assistant.data.cloud.resolveCloudProfile
import com.novelai.assistant.data.cloud.summarizeLocalOnlyCategories
import com.novelai.assistant.data.cloud.summarizePortableCategories
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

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

    @Test
    fun parseCloudErrorCodeAndErrorMappingCoverStructuredMultiAccountCodes() {
        assertEquals("unsupported_tenant", parseCloudErrorCode("""{"error":"unsupported_tenant"}"""))
        assertNull(parseCloudErrorCode(""))
        assertNull(parseCloudErrorCode("not-json"))
        assertNull(parseCloudErrorCode("""{"error":123}"""))

        assertEquals(
            "目前仅支持 Microsoft 个人账号，暂不支持学校或企业工作账号",
            CloudResponseException(403, "unsupported_tenant").message
        )
        assertEquals(
            "该 Google / Microsoft 账号已关联了另一个云同步空间，无法重复绑定",
            CloudResponseException(403, "identity_already_linked").message
        )
        assertEquals(
            "与本机当前关联的云账号不一致",
            CloudResponseException(403, "account_mismatch").message
        )
        assertEquals(
            "当前云同步暂未开放新账号注册",
            CloudResponseException(403, "registration_closed").message
        )
        assertEquals(
            "至少需保留一种登录方式，无法解绑最后一个身份",
            CloudResponseException(409, "last_identity").message
        )
        assertEquals(
            "请求过于频繁，请稍后再试",
            mapCloudErrorMessage(429, "rate_limited")
        )
    }

    @Test
    fun cloudApiUnlinkPostsProviderAndThrowsTypedErrorCodeOnLastIdentity() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse.Builder()
                    .code(200)
                    .addHeader("Content-Type", "application/json")
                    .body(
                        """
                        {
                          "accountId":"acc-1",
                          "name":"Google User",
                          "provider":"google",
                          "avatar":true,
                          "linked":["google"],
                          "profiles":[{"provider":"google","name":"Google User","avatar":true}]
                        }
                        """.trimIndent()
                    )
                    .build()
            )
            server.enqueue(
                MockResponse.Builder()
                    .code(409)
                    .addHeader("Content-Type", "application/json")
                    .body("""{"error":"last_identity"}""")
                    .build()
            )

            val api = CloudApi.forTesting(server.url("").toString())
            val updated = api.unlink("token-123", "microsoft")
            assertEquals(listOf("google"), updated.linked)
            assertEquals("google", updated.provider)

            val firstReq = server.takeRequest(5, TimeUnit.SECONDS)!!
            assertEquals("POST", firstReq.method)
            assertEquals("/v1/auth/unlink", firstReq.url.encodedPath)
            assertEquals("Bearer token-123", firstReq.headers["Authorization"])
            assertEquals("1", firstReq.headers["X-Boluomi-Account-Scope"])
            val bodyObj = cloudJson.parseToJsonElement(firstReq.body!!.utf8()).jsonObject
            assertEquals("microsoft", bodyObj["provider"]!!.jsonPrimitive.content)

            var caught: CloudResponseException? = null
            try {
                api.unlink("token-123", "google")
            } catch (e: CloudResponseException) {
                caught = e
            }
            assertEquals(409, caught?.status)
            assertEquals("last_identity", caught?.code)
            assertEquals("至少需保留一种登录方式，无法解绑最后一个身份", caught?.message)
        } finally {
            server.close()
        }
    }

    @Test
    fun cloudAccountUnlinkAndRefreshProfileUpdateSessionAndPruneStaleProfiles() = runBlocking {
        val server = MockWebServer()
        server.start()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val creds = FakeCredentialStore(
                mutableMapOf(
                    CloudAccount.LOCAL_ACCOUNT to "acc-1",
                    CloudAccount.SESSION to """
                        {
                          "token":"tok-google-session",
                          "profile":{
                            "name":"Google User",
                            "provider":"google",
                            "avatar":true,
                            "linked":["google","microsoft"],
                            "profiles":[
                              {"provider":"google","name":"Google User","avatar":true},
                              {"provider":"microsoft","name":"MS User","avatar":false}
                            ],
                            "accountId":"acc-1"
                          },
                          "cachedProfiles":{
                            "google":{"provider":"google","name":"Google User","avatar":true},
                            "microsoft":{"provider":"microsoft","name":"MS User","avatar":false}
                          }
                        }
                    """.trimIndent()
                )
            )
            val prefs = FakeProfilePreferenceStore("microsoft")
            val history = FakeHistoryChecker(false)
            val account = CloudAccount.forTesting(
                credentials = creds,
                profilePrefs = prefs,
                historyChecker = history,
                api = CloudApi.forTesting(server.url("").toString()),
                scope = testScope
            )
            assertEquals("microsoft", account.activeProfile.value?.displayProvider)

            // 1. 远端其它设备解绑 microsoft 后，refreshProfile 自动裁剪旧缓存并切回 google
            server.enqueue(
                MockResponse.Builder()
                    .code(200)
                    .addHeader("Content-Type", "application/json")
                    .body(
                        """
                        {
                          "accountId":"acc-1",
                          "name":"Google User",
                          "provider":"google",
                          "avatar":true,
                          "linked":["google"],
                          "profiles":[{"provider":"google","name":"Google User","avatar":true}]
                        }
                        """.trimIndent()
                    )
                    .build()
            )
            account.refreshProfile()
            assertEquals(listOf("google"), account.profile.value?.linked)
            assertEquals("google", account.activeProfile.value?.displayProvider)
            assertFalse(account.activeProfile.value?.availableProfiles?.containsKey("microsoft") == true)
            assertEquals("google", prefs.currentPreferredProvider())

            // 2. 在本机主动解绑备用 microsoft 身份时，保留 google 会话并自动切回 google 展示资料
            val secondaryAccountCreds = FakeCredentialStore(
                mutableMapOf(
                    CloudAccount.LOCAL_ACCOUNT to "acc-1",
                    CloudAccount.SESSION to """
                        {
                          "token":"tok-google-keep",
                          "profile":{
                            "name":"Google User",
                            "provider":"google",
                            "avatar":true,
                            "linked":["google","microsoft"],
                            "profiles":[
                              {"provider":"google","name":"Google User","avatar":true},
                              {"provider":"microsoft","name":"MS User","avatar":false}
                            ],
                            "accountId":"acc-1"
                          },
                          "cachedProfiles":{
                            "google":{"provider":"google","name":"Google User","avatar":true},
                            "microsoft":{"provider":"microsoft","name":"MS User","avatar":false}
                          }
                        }
                    """.trimIndent()
                )
            )
            val secondaryPrefs = FakeProfilePreferenceStore("microsoft")
            val secondaryAccount = CloudAccount.forTesting(
                credentials = secondaryAccountCreds,
                profilePrefs = secondaryPrefs,
                historyChecker = history,
                api = CloudApi.forTesting(server.url("").toString()),
                scope = testScope
            )
            server.enqueue(
                MockResponse.Builder()
                    .code(200)
                    .addHeader("Content-Type", "application/json")
                    .body(
                        """
                        {
                          "accountId":"acc-1",
                          "name":"Google User",
                          "provider":"google",
                          "avatar":true,
                          "linked":["google"],
                          "profiles":[{"provider":"google","name":"Google User","avatar":true}]
                        }
                        """.trimIndent()
                    )
                    .build()
            )
            secondaryAccount.unlinkProvider("microsoft")
            assertEquals("tok-google-keep", secondaryAccount.token)
            assertEquals(listOf("google"), secondaryAccount.profile.value?.linked)
            assertEquals("google", secondaryAccount.activeProfile.value?.displayProvider)
            assertEquals("google", secondaryPrefs.currentPreferredProvider())
            assertFalse(secondaryAccount.activeProfile.value?.availableProfiles?.containsKey("microsoft") == true)

            // 3. 解绑当前正在登录的 google 身份时，清理失效 session 但保留 LOCAL_ACCOUNT 与备用身份偏好
            val activeUnlinkCreds = FakeCredentialStore(
                mutableMapOf(
                    CloudAccount.LOCAL_ACCOUNT to "acc-1",
                    CloudAccount.SESSION to """
                        {
                          "token":"tok-google-active",
                          "profile":{
                            "name":"Google User",
                            "provider":"google",
                            "avatar":true,
                            "linked":["google","microsoft"],
                            "profiles":[
                              {"provider":"google","name":"Google User","avatar":true},
                              {"provider":"microsoft","name":"MS User","avatar":false}
                            ],
                            "accountId":"acc-1"
                          }
                        }
                    """.trimIndent()
                )
            )
            val activeUnlinkPrefs = FakeProfilePreferenceStore("google")
            val activeUnlinkAccount = CloudAccount.forTesting(
                credentials = activeUnlinkCreds,
                profilePrefs = activeUnlinkPrefs,
                historyChecker = history,
                api = CloudApi.forTesting(server.url("").toString()),
                scope = testScope
            )
            server.enqueue(
                MockResponse.Builder()
                    .code(200)
                    .addHeader("Content-Type", "application/json")
                    .body(
                        """
                        {
                          "accountId":"acc-1",
                          "name":"MS User",
                          "provider":"microsoft",
                          "avatar":false,
                          "linked":["microsoft"],
                          "profiles":[{"provider":"microsoft","name":"MS User","avatar":false}]
                        }
                        """.trimIndent()
                    )
                    .build()
            )
            var invalidated = false
            activeUnlinkAccount.unlinkProvider("google") {
                assertNull(activeUnlinkAccount.token)
                invalidated = true
            }
            assertTrue(invalidated)
            assertNull(activeUnlinkAccount.token)
            assertNull(activeUnlinkAccount.activeProfile.value)
            assertNull(activeUnlinkCreds.getDecrypted(CloudAccount.SESSION))
            assertEquals("acc-1", activeUnlinkCreds.getDecrypted(CloudAccount.LOCAL_ACCOUNT))
            assertTrue(activeUnlinkAccount.hasBoundLocalAccount.value)
            assertEquals("microsoft", activeUnlinkPrefs.currentPreferredProvider())
        } finally {
            testScope.cancel()
            server.close()
        }
    }

    @Test
    fun cloudAccountRefresh401ClearsSessionAndAccountSwitchResetsSyncTablesPreservingApiKeys() = runBlocking {
        val server = MockWebServer()
        server.start()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val creds = FakeCredentialStore(
                mutableMapOf(
                    CloudAccount.LOCAL_ACCOUNT to "acc-old",
                    CloudAccount.ATTEMPT to """{"attempt":"att-1","verifier":"ver-1"}""",
                    "provider_api_key_keep" to "sk-local-preserved",
                    CloudAccount.SESSION to """
                        {
                          "token":"tok-expired",
                          "profile":{
                            "name":"Google User",
                            "provider":"google",
                            "avatar":false,
                            "linked":["google"],
                            "accountId":"acc-old"
                          }
                        }
                    """.trimIndent()
                )
            )
            val prefs = FakeProfilePreferenceStore("google")
            val history = FakeHistoryChecker(true)
            val account = CloudAccount.forTesting(
                credentials = creds,
                profilePrefs = prefs,
                historyChecker = history,
                api = CloudApi.forTesting(server.url("").toString()),
                scope = testScope
            )

            // 1. refreshProfile 遇 401 时清理失效 session 但保留 LOCAL_ACCOUNT
            server.enqueue(
                MockResponse.Builder()
                    .code(401)
                    .addHeader("Content-Type", "application/json")
                    .body("""{"error":"session_required"}""")
                    .build()
            )
            account.refreshProfile()
            assertNull(account.token)
            assertNull(account.activeProfile.value)
            assertNull(creds.getDecrypted(CloudAccount.SESSION))
            assertEquals("acc-old", creds.getDecrypted(CloudAccount.LOCAL_ACCOUNT))
            assertEquals("登录凭证已过期，请重新使用 Google 或 Microsoft 登录", account.error.value)

            // 2. 切换云账号时清理 LOCAL_ACCOUNT/SESSION/ATTEMPT/偏好 与 4 张同步表（含 cloud_book_identity），保留 API Key 与业务表
            val executedSql = mutableListOf<String>()
            account.clearLocalAccountBinding {
                resetCloudSyncTables { sql -> executedSql.add(sql) }
                history.hasHistory = false
            }
            assertNull(creds.getDecrypted(CloudAccount.LOCAL_ACCOUNT))
            assertNull(creds.getDecrypted(CloudAccount.SESSION))
            assertNull(creds.getDecrypted(CloudAccount.ATTEMPT))
            assertNull(prefs.currentPreferredProvider())
            assertFalse(account.hasBoundLocalAccount.value)
            assertEquals("sk-local-preserved", creds.getDecrypted("provider_api_key_keep"))
            assertEquals(
                CLOUD_ACCOUNT_SWITCH_RESET_TABLES.map { "DELETE FROM $it" },
                executedSql
            )
            assertTrue(executedSql.contains("DELETE FROM cloud_book_identity"))
            assertTrue(executedSql.none { it.contains("books") || it.contains("chapters") })
        } finally {
            testScope.cancel()
            server.close()
        }
    }

    @Test
    fun switchFailureRetainsLocalAccountAndUnlinkToleratesPreferenceIoFailure() = runBlocking {
        val server = MockWebServer()
        server.start()
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            // 1. resetSyncState 抛异常时，session/pending 已失效但 LOCAL_ACCOUNT 不得被提前清空
            val switchCreds = FakeCredentialStore(
                mutableMapOf(
                    CloudAccount.LOCAL_ACCOUNT to "acc-keep",
                    CloudAccount.ATTEMPT to """{"attempt":"att-1","verifier":"ver-1"}""",
                    CloudAccount.SESSION to """
                        {
                          "token":"tok-switch-fail",
                          "profile":{"name":"User","provider":"google","avatar":false,"linked":["google"],"accountId":"acc-keep"}
                        }
                    """.trimIndent()
                )
            )
            val switchPrefs = FakeProfilePreferenceStore("google")
            val switchAccount = CloudAccount.forTesting(
                credentials = switchCreds,
                profilePrefs = switchPrefs,
                historyChecker = FakeHistoryChecker(true),
                api = CloudApi.forTesting(server.url("").toString()),
                scope = testScope
            )
            var threw = false
            try {
                switchAccount.clearLocalAccountBinding {
                    throw IllegalStateException("vault reset failed")
                }
            } catch (_: IllegalStateException) {
                threw = true
            }
            assertTrue(threw)
            assertNull(switchAccount.token)
            assertNull(switchCreds.getDecrypted(CloudAccount.SESSION))
            assertNull(switchCreds.getDecrypted(CloudAccount.ATTEMPT))
            assertEquals("acc-keep", switchCreds.getDecrypted(CloudAccount.LOCAL_ACCOUNT))
            assertTrue(switchAccount.hasBoundLocalAccount.value)

            // 2. 解绑当前身份后即使偏好读写抛 IOException，也应正常完成返回且本地 session 已清理
            val unlinkCreds = FakeCredentialStore(
                mutableMapOf(
                    CloudAccount.LOCAL_ACCOUNT to "acc-1",
                    CloudAccount.SESSION to """
                        {
                          "token":"tok-unlink-io",
                          "profile":{
                            "name":"Google User",
                            "provider":"google",
                            "avatar":false,
                            "linked":["google","microsoft"],
                            "accountId":"acc-1"
                          }
                        }
                    """.trimIndent()
                )
            )
            val failingPrefs = FakeProfilePreferenceStore("google", failOnWrite = true)
            val unlinkAccount = CloudAccount.forTesting(
                credentials = unlinkCreds,
                profilePrefs = failingPrefs,
                historyChecker = FakeHistoryChecker(false),
                api = CloudApi.forTesting(server.url("").toString()),
                scope = testScope
            )
            server.enqueue(
                MockResponse.Builder()
                    .code(200)
                    .addHeader("Content-Type", "application/json")
                    .body("""{"accountId":"acc-1","name":"MS","provider":"microsoft","avatar":false,"linked":["microsoft"]}""")
                    .build()
            )
            val result = unlinkAccount.unlinkProvider("google")
            assertEquals(listOf("microsoft"), result.linked)
            assertNull(unlinkAccount.token)
            assertNull(unlinkCreds.getDecrypted(CloudAccount.SESSION))
            assertEquals("acc-1", unlinkCreds.getDecrypted(CloudAccount.LOCAL_ACCOUNT))
        } finally {
            testScope.cancel()
            server.close()
        }
    }

    private class FakeCredentialStore(
        private val store: MutableMap<String, String> = mutableMapOf()
    ) : CloudCredentialStore {
        override fun getDecrypted(key: String): String? = store[key]?.takeIf { it.isNotEmpty() }
        override fun putEncrypted(key: String, plainText: String) {
            if (plainText.isEmpty()) store.remove(key) else store[key] = plainText
        }
        override fun containsEncrypted(key: String): Boolean = key in store
    }

    private class FakeProfilePreferenceStore(
        initial: String? = null,
        private val failOnWrite: Boolean = false
    ) : CloudProfilePreferenceStore {
        private val state = MutableStateFlow(initial)
        override val preferredProvider: Flow<String?> = state
        override suspend fun currentPreferredProvider(): String? = state.value
        override suspend fun setPreferredProvider(provider: String?) {
            if (failOnWrite) throw java.io.IOException("simulated datastore io failure")
            state.value = provider
        }
    }

    private class FakeHistoryChecker(var hasHistory: Boolean) : CloudSyncHistoryChecker {
        override suspend fun hasSyncHistory(): Boolean = hasHistory
    }
}
