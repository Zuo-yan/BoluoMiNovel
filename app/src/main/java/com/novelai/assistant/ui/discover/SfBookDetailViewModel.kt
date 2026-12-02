package com.novelai.assistant.ui.discover

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.novelai.assistant.data.db.NovelDatabase
import com.novelai.assistant.data.network.AiClientFactory
import com.novelai.assistant.data.network.StreamEvent
import com.novelai.assistant.data.repository.AiConfigRepository
import com.novelai.assistant.data.repository.ApiProviderConfig
import com.novelai.assistant.data.repository.TaskScene
import com.novelai.assistant.data.repository.UsageRepository
import com.novelai.assistant.data.sf.SfAuthorPortfolio
import com.novelai.assistant.data.sf.SfBookDetail
import com.novelai.assistant.data.sf.SfCloudShelf
import com.novelai.assistant.data.sf.SfComment
import com.novelai.assistant.data.sf.SfDownloadManager
import com.novelai.assistant.data.sf.SfException
import com.novelai.assistant.data.sf.SfFailureKind
import com.novelai.assistant.data.sf.SfLibraryRepository
import com.novelai.assistant.data.sf.SfReviewKind
import com.novelai.assistant.data.sf.SfSearchResult
import com.novelai.assistant.data.sf.SfSessionRepository
import com.novelai.assistant.data.sf.SfUpdateCheckStore
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

internal fun mergeSfComments(
    existing: List<SfComment>,
    nextPage: List<SfComment>
): List<SfComment> = (existing + nextPage).distinctBy { it.id }

internal fun applyReviewLikeCount(
    items: List<SfComment>,
    commentId: String,
    serverCount: Int?
): List<SfComment> = items.map { item ->
    if (item.id == commentId) {
        item.copy(favCount = serverCount?.coerceAtLeast(0) ?: (item.favCount + 1))
    } else {
        item
    }
}

internal const val SF_COMMENTS_PAGE_SIZE = 20
internal const val SF_REVIEW_WRITE_COOLDOWN_MS = 3_000L

internal fun resolveReviewAiMaxTokens(configured: Int): Int =
    if (configured > 0) minOf(configured, 1536) else 1536

data class SfCloudShelfState(
    val shelves: List<SfCloudShelf> = emptyList(),
    val loading: Boolean = false,
    val updatingShelfId: String? = null,
    val error: String? = null
) {
    val isOnShelf: Boolean get() = shelves.any { it.containsBook == true }
}

@HiltViewModel
class SfBookDetailViewModel @Inject constructor(
    private val session: SfSessionRepository,
    private val library: SfLibraryRepository,
    private val db: NovelDatabase,
    private val downloads: SfDownloadManager,
    private val aiConfigRepository: AiConfigRepository,
    private val aiClientFactory: AiClientFactory,
    private val usageRepository: UsageRepository,
    updateStore: SfUpdateCheckStore
) : ViewModel() {
    val updates = updateStore.updates

    private val _detailBook = MutableStateFlow<SfBookDetail?>(null)
    val detailBook = _detailBook.asStateFlow()

    private val _isDetailLoading = MutableStateFlow(false)
    val isDetailLoading = _isDetailLoading.asStateFlow()

    private val _detailError = MutableStateFlow<String?>(null)
    val detailError = _detailError.asStateFlow()

    private val _cloudShelf = MutableStateFlow(SfCloudShelfState())
    val cloudShelf = _cloudShelf.asStateFlow()
    private val _cloudShelfMsg = MutableStateFlow<String?>(null)
    val cloudShelfMsg = _cloudShelfMsg.asStateFlow()
    fun clearCloudShelfMsg() { _cloudShelfMsg.value = null }

    // 评论状态
    val sfSafety = session.safety
    val sfLoggedIn: StateFlow<Boolean> = combine(
        session.account,
        session.sessionExpired
    ) { account, _ ->
        session.hasSession || account != null
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), session.hasSession)

    private val _sfLoginPending = MutableStateFlow(false)
    val sfLoginPending = _sfLoginPending.asStateFlow()

    val comments = MutableStateFlow<List<SfComment>>(emptyList())
    private val _reviewKind = MutableStateFlow(SfReviewKind.SHORT)
    val reviewKind = _reviewKind.asStateFlow()
    private var commentsGeneration = 0
    val isCommentsLoading = MutableStateFlow(false)
    val isCommentsLoadingMore = MutableStateFlow(false)
    val commentsHasMore = MutableStateFlow(false)
    val commentsError = MutableStateFlow<String?>(null)
    private var commentsBookId: String? = null
    private var commentsPage = 0
    private var commentsJob: Job? = null
    private var cachedReviewBookId: String? = null
    private var cachedShortReviews: List<SfComment> = emptyList()
    private var cachedLongReviews: List<SfComment> = emptyList()

    // 短评发表与书评点赞互动状态
    private val _reviewDraft = MutableStateFlow("")
    val reviewDraft = _reviewDraft.asStateFlow()
    private val _postingReview = MutableStateFlow(false)
    val postingReview = _postingReview.asStateFlow()
    private val _reviewCooldownSeconds = MutableStateFlow(0)
    val reviewCooldownSeconds = _reviewCooldownSeconds.asStateFlow()
    private val _reviewActionError = MutableStateFlow<String?>(null)
    val reviewActionError = _reviewActionError.asStateFlow()
    private val _reviewActionNotice = MutableStateFlow<String?>(null)
    val reviewActionNotice = _reviewActionNotice.asStateFlow()
    private val _reviewRequiresLogin = MutableStateFlow(false)
    val reviewRequiresLogin = _reviewRequiresLogin.asStateFlow()
    private val _likingReviewIds = MutableStateFlow<Set<String>>(emptySet())
    val likingReviewIds = _likingReviewIds.asStateFlow()
    private val _likedReviewIds = MutableStateFlow<Set<String>>(emptySet())
    val likedReviewIds = _likedReviewIds.asStateFlow()
    private var reviewCooldownJob: Job? = null
    private var reviewCooldownUntilMs: Long = 0L

    // 长书评 AI 无剧透排雷状态
    private val _reviewAiState = MutableStateFlow<SfReviewAiUiState>(SfReviewAiUiState.Idle)
    val reviewAiState = _reviewAiState.asStateFlow()
    private var reviewAiJob: Job? = null
    private var reviewAiGeneration = 0L

    // 作者作品集状态
    val authorNovels = MutableStateFlow<List<SfSearchResult>>(emptyList())
    val isAuthorLoading = MutableStateFlow(false)
    val authorError = MutableStateFlow<String?>(null)
    val authorPortfolio = MutableStateFlow<SfAuthorPortfolio?>(null)
    private var authorJob: Job? = null

    // 目录页状态
    private val _directoryBusy = MutableStateFlow(false)
    val directoryBusy = _directoryBusy.asStateFlow()
    private val _directoryError = MutableStateFlow<String?>(null)
    val directoryError = _directoryError.asStateFlow()
    private var directoryJob: Job? = null

    private var detailJob: Job? = null
    private var cloudShelfJob: Job? = null
    private var cloudShelfBookId: String? = null

    private val selectedBook = MutableStateFlow<String?>(null)

    @OptIn(ExperimentalCoroutinesApi::class)
    val book = selectedBook
        .flatMapLatest { id -> if (id == null) flowOf(null) else db.bookDao().observeById(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    @OptIn(ExperimentalCoroutinesApi::class)
    val chapters = selectedBook
        .flatMapLatest { id -> if (id == null) flowOf(emptyList()) else db.chapterDao().observeByBook(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun selectLocal(id: String) {
        selectedBook.value = id
    }

    fun loadBookDetail(rawId: String) {
        val remoteCandidate = rawId.removePrefix("sf:")
        if (cachedReviewBookId != remoteCandidate) {
            cachedReviewBookId = remoteCandidate
            cachedShortReviews = emptyList()
            cachedLongReviews = emptyList()
            reviewAiGeneration++
            reviewAiJob?.cancel()
            reviewAiJob = null
            _reviewAiState.value = SfReviewAiUiState.Idle
            _reviewDraft.value = ""
            _reviewActionError.value = null
            _reviewActionNotice.value = null
            _reviewRequiresLogin.value = false
            _likingReviewIds.value = emptySet()
            _likedReviewIds.value = emptySet()
        }
        syncReviewCooldownFromGuard()
        detailJob?.cancel()
        _isDetailLoading.value = true
        _detailError.value = null
        _detailBook.value = null
        selectLocal(rawId)
        detailJob = viewModelScope.launch {
            try {
                val isSf = rawId.startsWith("sf:") || rawId.matches(Regex("\\d+"))
                if (isSf) {
                    val remoteId = rawId.removePrefix("sf:")
                    // 打开或同步书籍目录元数据到本地 Room
                    val localId = db.bookDao().getById("sf:$remoteId")?.takeIf { it.totalChapters > 0 }?.id
                        ?: library.openBook(remoteId)
                    selectLocal(localId)
                    // 拉取官方完整书籍详情（长简介、字数、分类、标签等）
                    val detail = session.novelDetail(remoteId)
                    val total = db.chapterDao().countByBook("sf:$remoteId")
                    _detailBook.value = detail.copy(totalChapters = if (total > 0) total else detail.totalChapters)
                } else {
                    // 本地书籍（TXT / EPUB 等）
                    selectLocal(rawId)
                    val local = db.bookDao().getById(rawId)
                    if (local != null) {
                        val localChapters = db.chapterDao().getByBook(rawId)
                        val totalWords = localChapters.sumOf { it.content.length.toLong() }
                        val previewIntro = localChapters.firstOrNull { it.content.isNotBlank() }?.content
                            ?.lines()?.filter { it.isNotBlank() }?.take(4)?.joinToString("\n")
                            ?: "本地导入书籍，可在阅读器中畅享沉浸阅读与 AI 伴读。"
                        _detailBook.value = SfBookDetail(
                            id = local.id,
                            title = local.title,
                            author = local.author.ifBlank { "本地作品" },
                            cover = local.coverUri,
                            intro = previewIntro,
                            tags = listOf(local.category.ifBlank { "本地书库" }, local.sourceType.name),
                            typeName = "本地导入",
                            isFinish = true,
                            charCount = totalWords,
                            totalChapters = localChapters.size,
                            latestChapterTitle = localChapters.lastOrNull()?.title.orEmpty()
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _detailError.value = e.message ?: "加载书籍详情失败"
            } finally {
                _isDetailLoading.value = false
            }
        }
    }

    fun loadCloudShelves(bookId: String) {
        val novelId = bookId.removePrefix("sf:")
        if (!novelId.matches(Regex("\\d+"))) return
        if (cloudShelfBookId == novelId && cloudShelfJob?.isActive == true) return
        cloudShelfJob?.cancel()
        cloudShelfBookId = novelId
        _cloudShelf.value = SfCloudShelfState(loading = true)
        cloudShelfJob = viewModelScope.launch {
            try {
                val shelves = session.cloudShelfOptions(novelId)
                _cloudShelf.value = SfCloudShelfState(shelves = shelves)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _cloudShelf.value = SfCloudShelfState(error = e.message ?: "加载云端书架失败")
            }
        }
    }

    fun addToCloudShelf(pocketId: String) {
        if (cloudShelfJob?.isActive == true) return
        val novelId = cloudShelfBookId ?: return
        val state = _cloudShelf.value
        val shelf = state.shelves.firstOrNull { it.id == pocketId } ?: return
        if (shelf.containsBook == true) return
        _cloudShelf.value = state.copy(updatingShelfId = pocketId, error = null)
        cloudShelfJob = viewModelScope.launch {
            try {
                val result = session.addToCloudShelf(novelId, pocketId)
                if (!result.success) {
                    _cloudShelf.value = state.copy(error = result.message)
                    return@launch
                }
                val shelves = state.shelves.map { if (it.id == pocketId) it.copy(containsBook = true) else it }
                _cloudShelf.value = state.copy(shelves = shelves, error = null)
                _cloudShelfMsg.value = result.message
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _cloudShelf.value = state.copy(error = e.message ?: "更新云端书架失败")
            }
        }
    }

    fun toggleBookshelf(bookId: String) {
        viewModelScope.launch {
            val current = db.bookDao().getById(bookId) ?: return@launch
            db.bookDao().updateInBookshelf(bookId, !current.inBookshelf)
        }
    }

    fun loadComments(novelId: String, kind: SfReviewKind = SfReviewKind.SHORT) {
        val remoteId = novelId.removePrefix("sf:")
        val generation = ++commentsGeneration
        commentsJob?.cancel()
        commentsBookId = remoteId
        commentsPage = 0
        _reviewKind.value = kind
        isCommentsLoading.value = false
        isCommentsLoadingMore.value = false
        comments.value = emptyList()
        commentsHasMore.value = false
        commentsError.value = null
        if (!remoteId.matches(Regex("\\d+"))) {
            return
        }
        isCommentsLoading.value = true
        commentsJob = viewModelScope.launch {
            try {
                val list = session.novelComments(remoteId, 1, kind)
                if (generation != commentsGeneration) return@launch
                val merged = mergeSfComments(emptyList(), list)
                comments.value = merged
                updateCachedReviews(remoteId, kind, merged)
                commentsPage = 1
                commentsHasMore.value = list.size >= SF_COMMENTS_PAGE_SIZE
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation == commentsGeneration) commentsError.value = e.message ?: "书评加载失败"
            } finally {
                if (generation == commentsGeneration) isCommentsLoading.value = false
            }
        }
    }

    fun loadMoreComments() {
        if (isCommentsLoading.value || isCommentsLoadingMore.value || !commentsHasMore.value) return
        val remoteId = commentsBookId ?: return
        val nextPage = commentsPage + 1
        val generation = commentsGeneration
        val kind = _reviewKind.value
        commentsJob = viewModelScope.launch {
            isCommentsLoadingMore.value = true
            commentsError.value = null
            try {
                val list = session.novelComments(remoteId, nextPage, kind)
                if (generation != commentsGeneration) return@launch
                val before = comments.value
                val merged = mergeSfComments(before, list)
                comments.value = merged
                updateCachedReviews(remoteId, kind, merged)
                commentsPage = nextPage
                // A short or duplicate-only page marks the end. This prevents
                // an infinite "load more" loop on an unsupported cursor.
                commentsHasMore.value = list.size >= SF_COMMENTS_PAGE_SIZE && merged.size > before.size
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation == commentsGeneration) commentsError.value = e.message ?: "更多书评加载失败"
            } finally {
                if (generation == commentsGeneration) isCommentsLoadingMore.value = false
            }
        }
    }

    private fun updateCachedReviews(remoteId: String, kind: SfReviewKind, items: List<SfComment>) {
        if (cachedReviewBookId != remoteId) {
            cachedReviewBookId = remoteId
            cachedShortReviews = emptyList()
            cachedLongReviews = emptyList()
        }
        if (kind == SfReviewKind.LONG) {
            cachedLongReviews = items
        } else {
            cachedShortReviews = items
        }
    }

    fun updateReviewDraft(text: String) {
        _reviewDraft.value = text
        if (_reviewActionError.value != null) _reviewActionError.value = null
    }

    fun clearReviewActionError() {
        _reviewActionError.value = null
        _reviewRequiresLogin.value = false
    }

    fun clearReviewActionNotice() {
        _reviewActionNotice.value = null
    }

    fun loginSf(username: String, password: String) {
        if (_sfLoginPending.value) return
        _sfLoginPending.value = true
        clearReviewActionError()
        viewModelScope.launch {
            try {
                session.login(username, password)
                _reviewActionNotice.value = "菠萝包账号已登录"
                cloudShelfBookId?.let { loadCloudShelves(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _reviewActionError.value = (e as? SfException)?.message ?: "登录失败，请重试"
            } finally {
                _sfLoginPending.value = false
            }
        }
    }

    fun submitShortReview(bookId: String) {
        if (_postingReview.value) return
        val remoteId = bookId.removePrefix("sf:")
        if (!remoteId.matches(Regex("\\d+"))) {
            _reviewActionError.value = "仅支持对菠萝包在线作品发表短评"
            return
        }
        if (!checkReviewWritePreconditions()) return
        val trimmed = _reviewDraft.value.trim()
        if (trimmed.isEmpty()) {
            _reviewActionError.value = "请输入短评内容后再发送"
            return
        }
        val cooldownRem = remainingReviewCooldownMillis()
        if (cooldownRem > 0L) {
            startReviewCooldown(cooldownRem)
            val sec = ((cooldownRem + 999L) / 1000L).coerceAtLeast(1L)
            _reviewActionError.value = "操作过于频繁，请 ${sec} 秒后再试"
            return
        }

        _postingReview.value = true
        clearReviewActionError()
        viewModelScope.launch {
            try {
                val created = session.postNovelComment(remoteId, trimmed)
                _reviewDraft.value = ""
                val updatedShort = mergeSfComments(listOf(created), cachedShortReviews)
                updateCachedReviews(remoteId, SfReviewKind.SHORT, updatedShort)
                if (_reviewKind.value == SfReviewKind.SHORT) {
                    comments.value = mergeSfComments(listOf(created), comments.value)
                }
                _reviewActionNotice.value = "短评已发表"
                startReviewCooldown(maxOf(SF_REVIEW_WRITE_COOLDOWN_MS, session.writeCooldownRemainingMillis()))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleReviewWriteFailure(e, "发表短评失败")
            } finally {
                _postingReview.value = false
            }
        }
    }

    fun likeReview(commentId: String) {
        if (commentId in _likingReviewIds.value) return
        if (commentId in _likedReviewIds.value) {
            _reviewActionNotice.value = "你已经赞过这条书评了"
            return
        }
        if (!checkReviewWritePreconditions()) return
        val cooldownRem = remainingReviewCooldownMillis()
        if (cooldownRem > 0L) {
            startReviewCooldown(cooldownRem)
            val sec = ((cooldownRem + 999L) / 1000L).coerceAtLeast(1L)
            _reviewActionError.value = "操作过于频繁，请 ${sec} 秒后再试"
            return
        }

        _likingReviewIds.update { it + commentId }
        clearReviewActionError()
        viewModelScope.launch {
            try {
                val serverCount = session.likeNovelComment(commentId)
                _likedReviewIds.update { it + commentId }
                comments.update { applyReviewLikeCount(it, commentId, serverCount) }
                cachedShortReviews = applyReviewLikeCount(cachedShortReviews, commentId, serverCount)
                cachedLongReviews = applyReviewLikeCount(cachedLongReviews, commentId, serverCount)
                startReviewCooldown(maxOf(SF_REVIEW_WRITE_COOLDOWN_MS, session.writeCooldownRemainingMillis()))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleReviewWriteFailure(e, "点赞书评失败")
            } finally {
                _likingReviewIds.update { it - commentId }
            }
        }
    }

    private fun checkReviewWritePreconditions(): Boolean {
        if (!session.hasSession) {
            _reviewRequiresLogin.value = true
            _reviewActionError.value = "请先登录菠萝包账号后再互动"
            return false
        }
        val safety = session.safety.value
        if (safety.blocked) {
            _reviewActionError.value = safety.message.ifBlank {
                if (safety.kind == SfFailureKind.RATE_LIMIT) {
                    "请求触发平台限流（429），写操作已暂停，请稍后再试"
                } else {
                    "账号触发安全验证（1148），请先到官方菠萝包 App 完成验证"
                }
            }
            return false
        }
        return true
    }

    private fun handleReviewWriteFailure(e: Exception, fallback: String) {
        if (e is SfException) {
            when (e.kind) {
                SfFailureKind.AUTH -> {
                    _reviewRequiresLogin.value = true
                    _reviewActionError.value = e.message?.ifBlank { null } ?: "登录状态已失效，请重新登录"
                }
                SfFailureKind.RISK -> {
                    _reviewActionError.value = e.message?.ifBlank { null }
                        ?: "账号需要安全验证（1148），请先到官方菠萝包 App 完成验证"
                }
                SfFailureKind.RATE_LIMIT -> {
                    e.retryAfterMillis?.takeIf { it > 0L }?.let { startReviewCooldown(it) }
                    _reviewActionError.value = e.message?.ifBlank { null } ?: "请求触发限流（429），已暂停操作"
                }
                SfFailureKind.COOLDOWN -> {
                    val retryMs = e.retryAfterMillis ?: SF_REVIEW_WRITE_COOLDOWN_MS
                    if (retryMs > 0L) startReviewCooldown(retryMs)
                    _reviewActionError.value = e.message?.ifBlank { null } ?: "操作冷却中，请稍后再试"
                }
                else -> {
                    _reviewActionError.value = e.message?.ifBlank { null } ?: fallback
                }
            }
        } else {
            _reviewActionError.value = e.message?.ifBlank { null } ?: fallback
        }
    }

    private fun remainingReviewCooldownMillis(): Long {
        val localRem = (reviewCooldownUntilMs - System.currentTimeMillis()).coerceAtLeast(0L)
        val guardRem = session.writeCooldownRemainingMillis().coerceAtLeast(0L)
        return maxOf(localRem, guardRem)
    }

    private fun syncReviewCooldownFromGuard() {
        val guardRem = session.writeCooldownRemainingMillis().coerceAtLeast(0L)
        if (guardRem > 0L) {
            startReviewCooldown(guardRem)
        }
    }

    private fun startReviewCooldown(durationMillis: Long) {
        if (durationMillis <= 0L) {
            reviewCooldownJob?.cancel()
            reviewCooldownUntilMs = 0L
            _reviewCooldownSeconds.value = 0
            return
        }
        val targetUntil = System.currentTimeMillis() + durationMillis
        if (targetUntil > reviewCooldownUntilMs) {
            reviewCooldownUntilMs = targetUntil
        }
        _reviewCooldownSeconds.value = ((reviewCooldownUntilMs - System.currentTimeMillis() + 999L) / 1000L)
            .toInt()
            .coerceAtLeast(1)
        reviewCooldownJob?.cancel()
        reviewCooldownJob = viewModelScope.launch {
            while (true) {
                val rem = reviewCooldownUntilMs - System.currentTimeMillis()
                if (rem <= 0L) {
                    _reviewCooldownSeconds.value = 0
                    break
                }
                _reviewCooldownSeconds.value = ((rem + 999L) / 1000L).toInt().coerceAtLeast(1)
                delay(minOf(rem, 1_000L))
            }
        }
    }

    private fun resolveReviewAiTarget(): Pair<ApiProviderConfig, String>? {
        val candidates = listOfNotNull(
            aiConfigRepository.resolveActive(TaskScene.COMPANION),
            aiConfigRepository.resolveActive(TaskScene.CONTINUATION)
        )
        return candidates.firstNotNullOfOrNull { (provider, routedModel) ->
            val model = routedModel.ifBlank { provider.selectedModel }.trim()
            if (model.isNotBlank()) provider to model else null
        }
    }

    fun generateReviewAiSummary(bookId: String) {
        val target = resolveReviewAiTarget()
        if (target == null) {
            reviewAiGeneration++
            reviewAiJob?.cancel()
            reviewAiJob = null
            _reviewAiState.value = SfReviewAiUiState.NoModelConfigured(
                "尚未配置可用 AI 模型或未选择模型名称。请前往底部「设置 → 模型与 API」添加并启用服务商（支持 OpenAI / DeepSeek / Claude / Gemini 等 BYOK 密钥），即可一键生成无剧透排雷。"
            )
            return
        }
        val (provider, effectiveModel) = target
        val effectiveProvider = provider.copy(selectedModel = effectiveModel)
        val remoteId = bookId.removePrefix("sf:")

        val generation = ++reviewAiGeneration
        reviewAiJob?.cancel()
        _reviewAiState.value = SfReviewAiUiState.Loading(receivedChars = 0, sourceLabel = "准备读取书评样本…")
        reviewAiJob = viewModelScope.launch {
            var promptTokens = 0L
            var completionTokens = 0L
            try {
                val sameBookComments = commentsBookId == remoteId
                val longList = when {
                    cachedReviewBookId == remoteId && cachedLongReviews.isNotEmpty() -> cachedLongReviews
                    sameBookComments && _reviewKind.value == SfReviewKind.LONG && comments.value.isNotEmpty() -> comments.value
                    remoteId.matches(Regex("\\d+")) -> try {
                        session.novelComments(remoteId, 1, SfReviewKind.LONG).also {
                            if (it.isNotEmpty()) updateCachedReviews(remoteId, SfReviewKind.LONG, it)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        emptyList()
                    }
                    else -> emptyList()
                }
                if (generation != reviewAiGeneration) return@launch

                val shortList = when {
                    longList.size >= SfReviewAiAdvisor.MIN_LONG_REVIEWS_BEFORE_SHORT_SUPPLEMENT -> emptyList()
                    cachedReviewBookId == remoteId && cachedShortReviews.isNotEmpty() -> cachedShortReviews
                    sameBookComments && _reviewKind.value == SfReviewKind.SHORT && comments.value.isNotEmpty() -> comments.value
                    remoteId.matches(Regex("\\d+")) -> try {
                        session.novelComments(remoteId, 1, SfReviewKind.SHORT).also {
                            if (it.isNotEmpty()) updateCachedReviews(remoteId, SfReviewKind.SHORT, it)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        emptyList()
                    }
                    else -> emptyList()
                }
                if (generation != reviewAiGeneration) return@launch

                val bookTitle = _detailBook.value?.title?.ifBlank { book.value?.title }
                    ?: book.value?.title
                    ?: "当前作品"
                val payload = SfReviewAiAdvisor.buildPromptPayload(
                    detail = _detailBook.value,
                    bookTitle = bookTitle,
                    longReviews = longList,
                    shortReviews = shortList
                )
                if (payload == null) {
                    if (generation == reviewAiGeneration) {
                        _reviewAiState.value = SfReviewAiUiState.Error("当前作品暂无可供分析的读者书评")
                    }
                    return@launch
                }

                _reviewAiState.value = SfReviewAiUiState.Loading(
                    receivedChars = 0,
                    sourceLabel = payload.sourceLabel
                )
                val raw = StringBuilder()
                var streamError: String? = null

                aiClientFactory.clientFor(effectiveProvider.kind)
                    .streamChat(
                        config = effectiveProvider,
                        messages = payload.messages,
                        maxTokens = resolveReviewAiMaxTokens(effectiveProvider.maxTokens),
                        temperature = 0.35f
                    )
                    .collect { event ->
                        if (generation != reviewAiGeneration) return@collect
                        when (event) {
                            is StreamEvent.Delta -> {
                                raw.append(event.text)
                                _reviewAiState.value = SfReviewAiUiState.Loading(
                                    receivedChars = SfReviewAiAdvisor.codePointLength(raw.toString()),
                                    sourceLabel = payload.sourceLabel
                                )
                            }
                            is StreamEvent.Usage -> {
                                promptTokens = maxOf(promptTokens, event.promptTokens)
                                completionTokens = maxOf(completionTokens, event.completionTokens)
                            }
                            is StreamEvent.Error -> {
                                streamError = event.message.ifBlank { "模型流式响应中断" }
                            }
                            is StreamEvent.Done -> Unit
                        }
                    }

                if (generation != reviewAiGeneration) return@launch
                if (streamError != null) {
                    _reviewAiState.value = SfReviewAiUiState.Error(streamError!!)
                    return@launch
                }

                val finalText = raw.toString().trim()
                if (finalText.isBlank()) {
                    _reviewAiState.value = SfReviewAiUiState.Error("模型未返回排雷结果，请稍后重试")
                    return@launch
                }
                val summary = SfReviewAiAdvisor.parseSummary(
                    rawText = finalText,
                    reviewCount = payload.totalIncludedCount,
                    sourceLabel = payload.sourceLabel,
                    modelLabel = "${effectiveProvider.providerName} · $effectiveModel"
                )
                if (!summary.hasStructuredSections) {
                    _reviewAiState.value = SfReviewAiUiState.Error(
                        "模型返回内容未符合无剧透排雷结构，为避免意外剧透未展示原文，请重试"
                    )
                    return@launch
                }
                _reviewAiState.value = SfReviewAiUiState.Success(summary)
            } catch (e: CancellationException) {
                if (generation == reviewAiGeneration && _reviewAiState.value is SfReviewAiUiState.Loading) {
                    _reviewAiState.value = SfReviewAiUiState.Idle
                }
                throw e
            } catch (e: Exception) {
                if (generation == reviewAiGeneration) {
                    _reviewAiState.value = SfReviewAiUiState.Error(
                        e.message?.ifBlank { null } ?: "AI 排雷分析失败，请检查模型配置与网络后重试"
                    )
                }
            } finally {
                if (promptTokens > 0 || completionTokens > 0) {
                    withContext(NonCancellable) {
                        runCatching { usageRepository.add(promptTokens, completionTokens) }
                    }
                }
            }
        }
    }

    fun cancelReviewAiSummary() {
        reviewAiGeneration++
        reviewAiJob?.cancel()
        reviewAiJob = null
        _reviewAiState.value = SfReviewAiUiState.Idle
    }

    fun loadAuthor(bookId: String) {
        authorJob?.cancel()
        if (!bookId.matches(Regex("\\d+"))) {
            authorNovels.value = emptyList()
            authorPortfolio.value = null
            authorError.value = "此作品没有可用于读取作者作品集的书号"
            return
        }
        authorNovels.value = emptyList()
        authorPortfolio.value = null
        authorError.value = null
        isAuthorLoading.value = true
        authorJob = viewModelScope.launch {
            try {
                val portfolio = session.authorPortfolio(bookId)
                authorPortfolio.value = portfolio
                // The public page carries titles and stable book IDs. The App detail
                // endpoint supplies cover/metadata; one malformed work does not erase others.
                authorNovels.value = coroutineScope {
                    portfolio.works.map { work ->
                        async {
                            runCatching { session.novelDetail(work.id) }.getOrNull()?.let { detail ->
                                SfSearchResult(
                                    id = work.id,
                                    title = detail.title.ifBlank { work.title },
                                    author = detail.author.ifBlank { portfolio.name },
                                    cover = detail.cover,
                                    intro = detail.intro,
                                    tags = detail.tags,
                                    point = detail.point,
                                    markCount = detail.markCount,
                                    viewTimes = detail.viewTimes
                                )
                            } ?: SfSearchResult(work.id, work.title, portfolio.name, null)
                        }
                    }.awaitAll().distinctBy { it.id }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                authorError.value = e.message ?: "作者作品加载失败"
            } finally {
                isAuthorLoading.value = false
            }
        }
    }

    fun refreshDirectory(id: String) {
        directoryJob?.cancel()
        directoryJob = viewModelScope.launch {
            _directoryBusy.value = true
            _directoryError.value = null
            try {
                library.openBook(id.removePrefix("sf:"))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _directoryError.value = e.message ?: "刷新目录失败"
            } finally {
                _directoryBusy.value = false
            }
        }
    }

    fun downloadUpdates(id: String) {
        viewModelScope.launch {
            _directoryError.value = null
            try {
                val added = updates.value[id]?.added.orEmpty().toSet()
                val targets = db.chapterDao().getByBook(id).filter { it.id in added && !it.downloaded }.map { it.id }
                if (targets.isEmpty()) error("没有待下载的新增章节，请先检查更新")
                downloads.start(id, targets)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _directoryError.value = e.message ?: "无法下载新增章节"
            }
        }
    }
}
