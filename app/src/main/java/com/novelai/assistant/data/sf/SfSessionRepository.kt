package com.novelai.assistant.data.sf

import android.content.Context
import com.novelai.assistant.data.security.SecureStorage
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SfSessionRepository @Inject constructor(
    private val api: SfApi,
    private val authorClient: SfAuthorClient,
    private val storage: SecureStorage,
    @ApplicationContext private val context: Context
) {
    private val lock = Mutex()
    private var cookie = storage.getDecrypted("sf_app_session").orEmpty()
    private val _account = MutableStateFlow<SfAccount?>(null)
    val account = _account.asStateFlow()
    private val _sessionExpired = MutableStateFlow(false)
    val sessionExpired = _sessionExpired.asStateFlow()
    private val _wealth = MutableStateFlow<SfWealth?>(null)
    val wealth = _wealth.asStateFlow()
    private val _cloudShelfRevision = MutableStateFlow(0L)
    val cloudShelfRevision = _cloudShelfRevision.asStateFlow()
    private val bookListPreviewLock = Any()
    private val bookListPreviewCache = object : LinkedHashMap<String, SfBookList>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SfBookList>?): Boolean = size > 64
    }
    val safety = api.guard.state
    suspend fun acknowledgeCooldown() = api.guard.acknowledgeCooldown()
    suspend fun forceBypassSafety() = api.guard.forceBypass()
    val hasSession get() = cookie.isNotBlank()
    private val decoder by lazy {
        context.assets.open("sf-map.json").bufferedReader().use { reader ->
            Json.parseToJsonElement(reader.readText()).jsonObject.mapValues { it.value.jsonPrimitive.content }
        }
    }

    suspend fun login(username: String, password: String) = lock.withLock {
        val (account, newCookie) = api.login(username, password)
        withContext(Dispatchers.IO) {
            storage.putEncrypted("sf_app_session", newCookie)
            storage.putEncrypted("sfacg_cookie", "") // obsolete web-cookie setting
        }
        api.guard.invalidatePending()
        api.clearShelfCache()
        cookie = newCookie
        _wealth.value = null
        _sessionExpired.value = false
        _account.value = account
        _cloudShelfRevision.value++
    }

    suspend fun validate() = lock.withLock {
        if (cookie.isBlank()) return@withLock
        inspectAccount()
        loadWealth()
    }

    private suspend fun inspectAccount() {
        try {
            _account.value = api.inspect(cookie)
        } catch (e: SfException) {
            if (e.kind == SfFailureKind.AUTH) clear(expired = true)
            throw e
        }
    }

    suspend fun logout() = lock.withLock { clear() }
    private fun clear(expired: Boolean = false) {
        api.guard.invalidatePending()
        cookie = ""
        api.clearShelfCache()
        _sessionExpired.value = expired
        _account.value = null
        _wealth.value = null
        storage.putEncrypted("sf_app_session", "")
        storage.putEncrypted("sfacg_cookie", "")
    }

    suspend fun refreshWealth() = lock.withLock {
        if (cookie.isBlank()) return@withLock
        loadWealth()
    }

    private suspend fun loadWealth() {
        try { _wealth.value = api.wealth(cookie) }
        catch (e: SfException) {
            _wealth.value = null
            when (e.kind) {
                SfFailureKind.AUTH -> inspectAccount()
                SfFailureKind.INVALID -> Unit
                else -> throw e
            }
        }
    }

    suspend fun sign(): SfSignResult {
        val result = api.sign(cookie)
        if (result.success) {
            refreshWealth()
        }
        return result
    }

    suspend fun search(keyword: String, page: Int = 1) = api.search(keyword, page)
    suspend fun hotSearchWords() = api.hotSearchWords()
    suspend fun browseRank(sort: String = "hot", page: Int = 1) = api.browseRank(sort, page)
    suspend fun novelDetail(id: String) = api.novelDetail(id)
    suspend fun authorPortfolio(bookId: String) = authorClient.portfolio(bookId)
    suspend fun paragraphComments(chapterId: String, page: Int = 1, sort: String = "hot", row: Int? = null) =
        api.paragraphComments(chapterId, page, sort = sort, row = row)
    suspend fun paragraphReplies(id: String) = api.paragraphReplies(id)
    suspend fun fetchOfficialTags() = api.fetchOfficialTags()
    suspend fun fetchCategories() = api.fetchCategories()
    suspend fun browseFiltered(filter: SfBrowseFilter, page: Int = 1, sort: String = "viewtimes") = api.browseFiltered(filter, page, sort = sort)
    suspend fun cloudShelfOptions(novelId: String) = lock.withLock { api.cloudShelfOptions(cookie, novelId) }
    suspend fun addToCloudShelf(novelId: String, pocketId: String) = lock.withLock {
        api.addToCloudShelf(cookie, novelId, pocketId).also { result ->
            if (result.success) _cloudShelfRevision.value++
        }
    }
    suspend fun removeFromCloudShelf(novelId: String, pocketId: String) = lock.withLock {
        api.removeFromCloudShelf(cookie, novelId, pocketId).also { removed ->
            if (removed) _cloudShelfRevision.value++
        }
    }
    suspend fun novelComments(novelId: String, page: Int = 1, kind: SfReviewKind = SfReviewKind.SHORT) =
        api.novelComments(novelId, page, kind = kind)
    suspend fun newRecommendations(page: Int = 1) = api.newRecommendations(page)
    suspend fun relatedBookLists(id: String, page: Int = 1) = api.relatedBookLists(id, page).also { lists ->
        synchronized(bookListPreviewLock) {
            lists.forEach { bookListPreviewCache[it.id] = it }
        }
    }
    fun cachedBookListPreview(listId: String): SfBookList? = synchronized(bookListPreviewLock) {
        bookListPreviewCache[listId]
    }
    suspend fun bookListDetail(listId: String) = api.bookListDetail(listId)
    suspend fun bookListNovelsPage(listId: String, page: Int = 1, size: Int = 20) = api.bookListNovelsPage(listId, page, size)
    suspend fun bookListNovels(listId: String, page: Int = 1, size: Int = 20) = api.bookListNovels(listId, page, size)

    suspend fun shelves() = lock.withLock { api.shelves(cookie) }
    suspend fun shelfBooks(id: String, name: String) = lock.withLock { api.shelfBooks(cookie, id, name) }
    suspend fun catalog(id: String) = api.catalog(id)
    suspend fun chapter(id: String, paid: Boolean): String =
        withContext(Dispatchers.IO) {
            api.chapter(id, cookie, paid) { raw -> buildString { raw.forEach { append(decoder[it.toString()] ?: it) } } }
        }

    suspend fun chapterWithComments(
        id: String,
        paid: Boolean
    ): Pair<String, List<SfParagraphCommentSummary>> =
        withContext(Dispatchers.IO) {
            api.chapterWithComments(id, cookie, paid) { raw ->
                buildString { raw.forEach { append(decoder[it.toString()] ?: it) } }
            }
        }
}
