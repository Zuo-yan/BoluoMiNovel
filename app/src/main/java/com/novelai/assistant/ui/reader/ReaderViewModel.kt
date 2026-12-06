package com.novelai.assistant.ui.reader

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.novelai.assistant.data.db.BookEntity
import com.novelai.assistant.data.db.BookSourceType
import com.novelai.assistant.data.db.BookmarkEntity
import com.novelai.assistant.data.db.ChapterEntity
import com.novelai.assistant.data.network.AiClientFactory
import com.novelai.assistant.data.network.StreamEvent
import com.novelai.assistant.data.prefs.AppThemeMode
import com.novelai.assistant.data.prefs.PageMode
import com.novelai.assistant.data.prefs.ReaderBgTheme
import com.novelai.assistant.data.prefs.ReadingPreferencesRepository
import com.novelai.assistant.data.prefs.ReadingSettings
import com.novelai.assistant.data.prefs.SortDirection
import com.novelai.assistant.data.repository.AiConfigRepository
import com.novelai.assistant.data.repository.ApiProviderConfig
import com.novelai.assistant.data.repository.BookRepository
import com.novelai.assistant.data.repository.TaskScene
import com.novelai.assistant.data.repository.UsageRepository
import com.novelai.assistant.data.sf.BookExportFormat
import com.novelai.assistant.data.sf.SfAccount
import com.novelai.assistant.data.sf.SfException
import com.novelai.assistant.data.sf.SfFailureKind
import com.novelai.assistant.data.sf.SfParagraphComment
import com.novelai.assistant.data.sf.SfSessionRepository
import com.novelai.assistant.data.sf.SfWealth
import com.novelai.assistant.data.tts.TtsPlayer
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject

typealias TtsTimerMode = com.novelai.assistant.data.tts.TtsTimerMode

@HiltViewModel
class ReaderViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val bookRepository: BookRepository,
    private val readingPreferencesRepository: ReadingPreferencesRepository,
    private val sfSessionRepository: SfSessionRepository,
    private val ttsPlayer: TtsPlayer,
    private val aiConfigRepository: AiConfigRepository,
    private val aiClientFactory: AiClientFactory,
    private val usageRepository: UsageRepository
) : ViewModel() {

    val sfAccount: StateFlow<SfAccount?> = sfSessionRepository.account
    val sfWealth: StateFlow<SfWealth?> = sfSessionRepository.wealth
    val sfSafety = sfSessionRepository.safety
    val sfLoggedIn: StateFlow<Boolean> = combine(
        sfAccount,
        sfSessionRepository.sessionExpired
    ) { account, _ ->
        sfSessionRepository.hasSession || account != null
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), sfSessionRepository.hasSession)
    private val _sfLoginPending = MutableStateFlow(false)
    val sfLoginPending = _sfLoginPending.asStateFlow()

    val bookId: String = savedStateHandle["bookId"] ?: ""
    private val requestedChapterIndex: Int = savedStateHandle.get<Int>("chapter") ?: -1

    fun readPosition(chapterId: String): ReadingAnchor =
        readingPreferencesRepository.getChapterAnchor(chapterId)

    fun savePosition(chapterId: String, anchor: ReadingAnchor) {
        if (chapterId != currentChapter.value?.id) return
        val chapterIdx = currentChapter.value?.chapterIndex ?: _chapterIndex.value
        readingPreferencesRepository.saveChapterAnchor(bookId, chapterId, chapterIdx, anchor)
    }

    val book: StateFlow<BookEntity?> = bookRepository.observeBook(bookId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    private val _chapterIndex = MutableStateFlow(-1)
    val chapterIndex: StateFlow<Int> = _chapterIndex.asStateFlow()

    val chapters: StateFlow<List<ChapterEntity>> = bookRepository.observeChapters(bookId)
        .onEach { list ->
            if (_chapterIndex.value == -1 && list.isNotEmpty()) {
                val index = initialChapterIndex(list)
                if (_chapterIndex.value == -1) _chapterIndex.value = index
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val bookmarks: StateFlow<List<BookmarkEntity>> = bookRepository.observeBookmarks(bookId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val settings: StateFlow<ReadingSettings> = readingPreferencesRepository.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ReadingSettings())

    private var lastViewedChapterId: String? = null

    val currentChapter: StateFlow<ChapterEntity?> =
        combine(chapters, _chapterIndex) { list, idx ->
            val resolved = if (idx in list.indices) list[idx] else null
            if (resolved != null) lastViewedChapterId = resolved.id
            resolved
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    // UI 开关
    private val _chromeVisible = MutableStateFlow(true)
    val chromeVisible: StateFlow<Boolean> = _chromeVisible.asStateFlow()

    private val _tocOpen = MutableStateFlow(false)
    val tocOpen: StateFlow<Boolean> = _tocOpen.asStateFlow()

    private val _settingsOpen = MutableStateFlow(false)
    val settingsOpen: StateFlow<Boolean> = _settingsOpen.asStateFlow()

    private val _tocFilter = MutableStateFlow(TocFilter.ALL)
    val tocFilter: StateFlow<TocFilter> = _tocFilter.asStateFlow()

    private val _tocDrawerTab = MutableStateFlow(ReaderDrawerTab.TOC)
    val tocDrawerTab: StateFlow<ReaderDrawerTab> = _tocDrawerTab.asStateFlow()

    private val _bookmarkJumpSeq = MutableStateFlow(0L)
    val bookmarkJumpSeq: StateFlow<Long> = _bookmarkJumpSeq.asStateFlow()

    // 划线即问 / 选段朗读
    private val _quotedText = MutableStateFlow<String?>(null)
    val quotedText: StateFlow<String?> = _quotedText.asStateFlow()

    private val _quotedParaIndex = MutableStateFlow<Int?>(null)
    val quotedParaIndex: StateFlow<Int?> = _quotedParaIndex.asStateFlow()

    // 间贴（SF 段落吐槽与回复）
    private val tsukkomi = ReaderTsukkomiController(
        scope = viewModelScope,
        fetchComments = { chapterId, sort, row, page ->
            bookRepository.remoteParagraphComments(chapterId, sort, row, page)
        },
        fetchReplies = { commentId ->
            bookRepository.remoteParagraphReplies(commentId)
        },
        postComment = { chapterId, content, row ->
            sfSessionRepository.postParagraphComment(chapterId, content, row)
        },
        replyComment = { commentId, content ->
            sfSessionRepository.replyParagraphComment(commentId, content)
        },
        likeComment = { commentId ->
            sfSessionRepository.likeParagraphComment(commentId)
        },
        isLoggedIn = { sfSessionRepository.hasSession },
        safetyState = { sfSessionRepository.safety.value },
        writeCooldownRemainingMillis = { sfSessionRepository.writeCooldownRemainingMillis() },
        generateAiReplies = { paragraph, chapterTitle, replyToContent ->
            generateTsukkomiAiSuggestions(paragraph, chapterTitle, replyToContent)
        }
    )
    val paragraphComments: StateFlow<List<SfParagraphComment>> = tsukkomi.comments
    val paragraphCommentsLoading: StateFlow<Boolean> = tsukkomi.loading
    val paragraphCommentsLoadingMore: StateFlow<Boolean> = tsukkomi.loadingMore
    val paragraphCommentsError: StateFlow<String?> = tsukkomi.error
    val paragraphCommentsSort: StateFlow<String> = tsukkomi.sort
    val paragraphCommentsOpen: StateFlow<Boolean> = tsukkomi.open
    val paragraphCommentsQuote: StateFlow<String> = tsukkomi.quote
    val paragraphCommentsRow: StateFlow<Int?> = tsukkomi.row
    val paragraphCommentCounts: StateFlow<Map<Int, Int>> = tsukkomi.commentCounts
    val expandedParagraphReplies: StateFlow<Set<String>> = tsukkomi.expandedReplies
    val replyThreads: StateFlow<Map<String, ReplyThread>> = tsukkomi.replyThreads
    val paragraphCommentDraft: StateFlow<String> = tsukkomi.commentDraft
    val postingParagraphComment: StateFlow<Boolean> = tsukkomi.postingComment
    val paragraphReplyDrafts: StateFlow<Map<String, String>> = tsukkomi.replyDrafts
    val postingParagraphReplyIds: StateFlow<Set<String>> = tsukkomi.postingReplyIds
    val likingParagraphCommentIds: StateFlow<Set<String>> = tsukkomi.likingCommentIds
    val likedParagraphCommentIds: StateFlow<Set<String>> = tsukkomi.likedCommentIds
    val tsukkomiCooldownSeconds: StateFlow<Int> = tsukkomi.cooldownSeconds
    val tsukkomiInteractionError: StateFlow<String?> = tsukkomi.interactionError
    val tsukkomiInteractionNotice: StateFlow<String?> = tsukkomi.interactionNotice
    val tsukkomiRequiresLogin: StateFlow<Boolean> = tsukkomi.interactionRequiresLogin
    val tsukkomiAiSuggestions: StateFlow<List<String>> = tsukkomi.aiSuggestions
    val tsukkomiAiGenerating: StateFlow<Boolean> = tsukkomi.aiGenerating
    val tsukkomiAiError: StateFlow<String?> = tsukkomi.aiError
    val tsukkomiAiTargetCommentId: StateFlow<String?> = tsukkomi.aiTargetCommentId

    fun loadReplies(id: String) = tsukkomi.loadReplies(id)

    private fun resolveCompanionAiTarget(): Pair<ApiProviderConfig, String>? {
        val candidates = listOfNotNull(
            aiConfigRepository.resolveActive(TaskScene.COMPANION),
            aiConfigRepository.resolveActive(TaskScene.CONTINUATION)
        )
        return candidates.firstNotNullOfOrNull { (provider, routedModel) ->
            val model = routedModel.ifBlank { provider.selectedModel }.trim()
            if (model.isNotBlank()) provider to model else null
        }
    }

    private suspend fun generateTsukkomiAiSuggestions(
        paragraph: String,
        chapterTitle: String,
        replyToContent: String?
    ): List<String> {
        val target = resolveCompanionAiTarget()
            ?: error("尚未配置可用 AI 模型。请前往「设置 → 模型与 API」添加并启用服务商（伴读/续写场景）")
        val (provider, model) = target
        val effectiveProvider = provider.copy(selectedModel = model)
        val messages = TsukkomiAiReplyHelper.buildPromptMessages(
            paragraph = paragraph,
            chapterTitle = chapterTitle,
            replyToContent = replyToContent
        )
        val raw = StringBuilder()
        var streamError: String? = null
        var promptTokens = 0L
        var completionTokens = 0L
        try {
            aiClientFactory.clientFor(effectiveProvider.kind)
                .streamChat(
                    config = effectiveProvider,
                    messages = messages,
                    maxTokens = minOf(effectiveProvider.maxTokens.takeIf { it > 0 } ?: 320, 480),
                    temperature = 0.8f
                )
                .collect { event ->
                    when (event) {
                        is StreamEvent.Delta -> raw.append(event.text)
                        is StreamEvent.Usage -> {
                            promptTokens = maxOf(promptTokens, event.promptTokens)
                            completionTokens = maxOf(completionTokens, event.completionTokens)
                        }
                        is StreamEvent.Error -> {
                            streamError = event.message.ifBlank { "AI 神评流式响应中断" }
                        }
                        is StreamEvent.Done -> Unit
                    }
                }
        } finally {
            if (promptTokens > 0L || completionTokens > 0L) {
                withContext(NonCancellable) {
                    runCatching { usageRepository.add(promptTokens, completionTokens) }
                }
            }
        }
        if (streamError != null) error(streamError!!)
        return TsukkomiAiReplyHelper.parseSuggestions(raw.toString())
    }

    // 目录树（分支缩进）
    val tocDirection = readingPreferencesRepository.tocDirection
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), SortDirection.ASC)

    val tocItems: StateFlow<List<TocItem>> =
        combine(chapters, _tocFilter, tocDirection) { list, filter, direction ->
            ReaderTocTree.filterAndBuild(list, filter, direction)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private var progressJob: Job? = null
    private val reload = MutableStateFlow(0)
    private val _chapterError = MutableStateFlow<String?>(null)
    val chapterError: StateFlow<String?> = _chapterError.asStateFlow()
    private val _chapterFailureKind = MutableStateFlow<SfFailureKind?>(null)
    val chapterFailureKind: StateFlow<SfFailureKind?> = _chapterFailureKind.asStateFlow()

    private val _exportMessage = MutableStateFlow<String?>(null)
    val exportMessage: StateFlow<String?> = _exportMessage.asStateFlow()

    fun retryChapter() { reload.value++ }

    fun reconnectSf(username: String, password: String) {
        if (_sfLoginPending.value) return
        val chapterId = currentChapter.value?.id
        _sfLoginPending.value = true
        viewModelScope.launch {
            try {
                sfSessionRepository.login(username, password)
                tsukkomi.clearInteractionMessages()
                _exportMessage.value = "菠萝包账号已登录"
                if (currentChapter.value?.id == chapterId &&
                    (_chapterError.value != null || currentChapter.value?.content.isNullOrBlank())
                ) {
                    retryChapter()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = (e as? SfException)?.message ?: "登录失败，请重试"
                if (currentChapter.value?.id == chapterId && _chapterFailureKind.value == SfFailureKind.AUTH) {
                    _chapterError.value = msg
                } else {
                    _exportMessage.value = msg
                }
            } finally {
                _sfLoginPending.value = false
            }
        }
    }

    /** 从官方 App 购章回到应用后，刷新账号资产（只读）并重新请求本章正文 */
    fun refreshAfterPurchase() {
        if (sfSessionRepository.hasSession) {
            viewModelScope.launch { runCatching { sfSessionRepository.refreshWealth() } }
        }
        reload.value++
    }

    fun clearExportMessage() { _exportMessage.value = null }

    init {
        var summaryChapterId: String? = null
        var summaryRequestedFor: String? = null
        viewModelScope.launch {
            combine(currentChapter, reload) { chapter, retry -> Triple(chapter?.id, chapter?.content?.isBlank(), retry) }
                .distinctUntilChanged().collectLatest { (id, empty, _) ->
                    _chapterError.value = null
                    _chapterFailureKind.value = null
                    if (id != summaryChapterId) {
                        summaryChapterId = id
                        summaryRequestedFor = null
                        tsukkomi.clearCommentCounts()
                    }
                    try {
                        if (id == null) {
                            bookRepository.prepareBookForReading(bookId)
                        } else {
                            val source = bookRepository.getBook(bookId)
                            if (source?.sourceType == BookSourceType.BOLUOBAO &&
                                summaryRequestedFor != id
                            ) {
                                summaryRequestedFor = id
                                val (_, summaries) = bookRepository.readableChapterWithComments(id)
                                if (summaryChapterId == id) {
                                    tsukkomi.setCommentCounts(summaries.associate { it.row to it.count })
                                }
                            } else if (empty == true) {
                                bookRepository.readableChapter(id)
                            }
                        }
                    } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            val kind = (e as? SfException)?.kind
                            _chapterFailureKind.value = kind
                            _chapterError.value = e.message ?: "正文加载失败"
                            // 正文仍为空时重置间贴摘要标记，确保购章后重试能重新完整加载
                            if (empty == true || e !is SfException) {
                                summaryRequestedFor = null
                            }
                            if (kind == SfFailureKind.UNPURCHASED &&
                                sfSessionRepository.hasSession &&
                                sfSessionRepository.wealth.value == null
                            ) {
                                viewModelScope.launch {
                                    runCatching { sfSessionRepository.refreshWealth() }
                                }
                            }
                    }
                }
        }
        // 仅当后台未在朗读其他书籍时，才自动同步书籍与章节上下文
        fun canBindTts(): Boolean {
            val playingBook = ttsPlayer.currentBookId.value
            return playingBook.isBlank() || playingBook == bookId
        }

        chapters.onEach { list ->
            val viewedId = lastViewedChapterId
            if (viewedId != null && list.isNotEmpty()) {
                val relocated = list.indexOfFirst { it.id == viewedId }
                if (relocated >= 0 && relocated != _chapterIndex.value) {
                    _chapterIndex.value = relocated
                }
            }
            if (list.isNotEmpty() && canBindTts()) {
                val bTitle = book.value?.title ?: ""
                ttsPlayer.bindBookContext(bookId, bTitle, list)
            }
        }.launchIn(viewModelScope)

        book.onEach { b ->
            if (b != null && canBindTts()) {
                ttsPlayer.bindBookContext(bookId, b.title, chapters.value)
            }
        }.launchIn(viewModelScope)

        // 观察全局 TtsPlayer 的书籍与章节索引变化（不向单例绑入短命 viewModelScope 回调），自动同步刷新阅读器当前章
        combine(
            ttsPlayer.currentBookId,
            ttsPlayer.currentChapterIndex,
            ttsPlayer.speaking,
            ttsPlayer.paused,
            ttsPlayer.isSwitchingChapter
        ) { playingBookId, playingIdx, speaking, paused, switching ->
            Triple(playingBookId, playingIdx, speaking || paused || switching)
        }
            .distinctUntilChanged()
            .drop(1)
            .onEach { (playingBookId, playingIdx, isActive) ->
                if (playingBookId == bookId && isActive && playingIdx in chapters.value.indices && playingIdx != _chapterIndex.value) {
                    _targetPageOnChapterLoad.value = 0
                    _chapterIndex.value = playingIdx
                    scheduleProgressSave()
                }
            }
            .launchIn(viewModelScope)
    }

    private suspend fun initialChapterIndex(chapters: List<ChapterEntity>): Int {
        val playingIndex = ttsPlayer.currentChapterIndex.value
        if (ttsPlayer.currentBookId.value == bookId && playingIndex in chapters.indices &&
            (ttsPlayer.speaking.value || ttsPlayer.paused.value || ttsPlayer.isSwitchingChapter.value)
        ) {
            return playingIndex
        }

        return resolveResumeChapterIndex(
            chapters = chapters,
            requestedIndex = requestedChapterIndex,
            savedChapterId = readingPreferencesRepository.getLastChapterId(bookId),
            savedIndex = readingPreferencesRepository.getLastChapterIndex(bookId),
            databaseIndex = (book.value ?: bookRepository.getBook(bookId))?.currentReadingChapterIndex ?: -1,
            hasAnchor = readingPreferencesRepository::hasChapterAnchor
        )
    }

    private val _targetPageOnChapterLoad = MutableStateFlow<Int?>(null)
    val targetPageOnChapterLoad: StateFlow<Int?> = _targetPageOnChapterLoad.asStateFlow()

    fun openPreviousChapter() {
        val idx = _chapterIndex.value
        if (idx > 0) {
            _targetPageOnChapterLoad.value = -1
            setChapterIndex(idx - 1)
        }
    }

    fun openNextChapter() {
        val idx = _chapterIndex.value
        if (idx < chapters.value.lastIndex) {
            _targetPageOnChapterLoad.value = 0
            setChapterIndex(idx + 1)
        }
    }

    fun consumeTargetPage(): Int? {
        val target = _targetPageOnChapterLoad.value
        _targetPageOnChapterLoad.value = null
        return target
    }

    fun setChapterIndex(index: Int) {
        if (index == _chapterIndex.value) return
        // 听书中手动切章：停止当前朗读（自动连播由全局 TtsPlayer 自治驱动）
        if (ttsPlayer.speaking.value || ttsPlayer.paused.value || ttsPlayer.isSwitchingChapter.value) ttsPlayer.stop()
        _chapterIndex.value = index
        scheduleProgressSave()
    }

    // ---- 听书（TTS）与定时器 ----
    val ttsReady = ttsPlayer.ready
    val ttsSpeaking = ttsPlayer.speaking
    val ttsPaused = ttsPlayer.paused
    val ttsPosition = ttsPlayer.position
    val ttsSpeed: StateFlow<Float> = ttsPlayer.rate
    val ttsTimerMode: StateFlow<TtsTimerMode> = ttsPlayer.timerMode
    val ttsTimerRemainingSeconds: StateFlow<Int?> = ttsPlayer.timerRemainingSeconds

    val isCurrentBookSpeaking: StateFlow<Boolean> = combine(
        ttsPlayer.currentBookId,
        ttsPlayer.speaking,
        ttsPlayer.paused,
        ttsPlayer.isSwitchingChapter
    ) { currentId, speaking, paused, switching ->
        currentId == bookId && (speaking || paused || switching)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    fun setTtsSpeed(speed: Float) {
        ttsPlayer.setRate(speed)
    }

    fun setTtsTimerMode(mode: TtsTimerMode) {
        ttsPlayer.setTimerMode(mode)
    }

    /** 开始/停止朗读当前章；支持指定起始段落，读毕由全局 TtsPlayer 自治连播下一章 */
    fun toggleTts(startIndex: Int = 0) {
        if (ttsPlayer.speaking.value || ttsPlayer.paused.value || ttsPlayer.isSwitchingChapter.value) {
            val sameBook = ttsPlayer.currentBookId.value == bookId
            ttsPlayer.stop()
            if (!sameBook) {
                startTts(startIndex)
            }
        } else {
            startTts(startIndex)
        }
    }

    fun startTts(startIndex: Int = 0) {
        val chapter = currentChapter.value ?: chapters.value.getOrNull(_chapterIndex.value) ?: return
        startTtsForChapter(chapter, startIndex)
    }

    fun startTtsForChapter(chapter: ChapterEntity, startIndex: Int = 0) {
        val bTitle = book.value?.title?.ifBlank { null } ?: chapter.title
        ttsPlayer.bindBookContext(bookId, bTitle, chapters.value)
        if (chapter.content.isBlank()) {
            val requestGeneration = ttsPlayer.playbackGeneration
            viewModelScope.launch {
                try {
                    val loaded = bookRepository.readableChapter(chapter.id)
                    if (requestGeneration == ttsPlayer.playbackGeneration && _chapterIndex.value == chapter.chapterIndex) {
                        startTtsForChapter(loaded, startIndex)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (requestGeneration == ttsPlayer.playbackGeneration) {
                        _chapterError.value = e.message ?: "本章无法朗读"
                        ttsPlayer.stop()
                    }
                }
            }
            return
        }
        val paragraphs = Paginator.splitParagraphs(chapter.content)
        if (paragraphs.isEmpty()) {
            ttsPlayer.play(
                paragraphs = emptyList(),
                startIndex = 0,
                chapterIndex = chapter.chapterIndex,
                chapterTitle = chapter.title,
                onChapterEnd = null
            )
            return
        }
        val firstReadable = paragraphs.indexOfFirst { it.isNotBlank() }.coerceAtLeast(0)
        var validIndex = startIndex.coerceIn(0, paragraphs.lastIndex)
        while (validIndex in paragraphs.indices && paragraphs[validIndex].isBlank()) validIndex++
        if (validIndex !in paragraphs.indices) validIndex = firstReadable
        ttsPlayer.play(
            paragraphs = paragraphs,
            startIndex = validIndex,
            chapterIndex = chapter.chapterIndex,
            chapterTitle = chapter.title,
            onChapterEnd = null
        )
    }

    fun pauseTts() {
        ttsPlayer.pause()
    }

    fun resumeTts() {
        ttsPlayer.resume()
    }

    fun stopTts(resetTimer: Boolean = false) {
        if (ttsPlayer.speaking.value || ttsPlayer.paused.value || ttsPlayer.isSwitchingChapter.value) ttsPlayer.stop()
        if (resetTimer) {
            ttsPlayer.resetTimer()
        }
    }

    override fun onCleared() {
        // 清理外部切章回调，确保不留任何失效 viewModelScope 引用
        ttsPlayer.clearChapterEndCallback()
        // 如果正在听书，保持后台播放器与前台服务继续运行，不因 Activity/ViewModel 回收而强杀
        val isTtsActive = ttsPlayer.speaking.value || ttsPlayer.paused.value || ttsPlayer.isSwitchingChapter.value
        if (!isTtsActive) {
            ttsPlayer.stop()
        }
        // 兜底保存进度（使用 Application 作用域协程，不阻塞主线程）
        val isThisBookTtsActive = isTtsActive && ttsPlayer.currentBookId.value == bookId
        val idx = if (isThisBookTtsActive) ttsPlayer.currentChapterIndex.value else _chapterIndex.value
        if (idx >= 0) {
            bookRepository.saveProgressAsync(bookId, idx, chapters.value.size)
        }
        super.onCleared()
    }

    fun toggleChrome() { _chromeVisible.value = !_chromeVisible.value }

    fun openToc(initialTab: ReaderDrawerTab = ReaderDrawerTab.TOC) {
        _tocDrawerTab.value = initialTab
        _tocOpen.value = true
        _chromeVisible.value = false
    }
    fun closeToc() { _tocOpen.value = false }
    fun setTocDrawerTab(tab: ReaderDrawerTab) { _tocDrawerTab.value = tab }
    fun openSettings() { _settingsOpen.value = true }
    fun closeSettings() { _settingsOpen.value = false }

    fun setTocFilter(filter: TocFilter) { _tocFilter.value = filter }

    fun toggleTocDirection() {
        viewModelScope.launch { readingPreferencesRepository.toggleTocDirection() }
    }

    fun toggleBookmarkAt(anchor: ReadingAnchor) {
        val chapter = currentChapter.value ?: return
        val existing = ReaderBookmarkHelper.findMatchingBookmark(
            bookmarks = bookmarks.value,
            chapterId = chapter.id,
            paragraphIndex = anchor.paragraph
        )
        viewModelScope.launch {
            if (existing != null) {
                bookRepository.deleteBookmark(existing.id)
                _exportMessage.value = "已移除书签"
            } else {
                val excerpt = ReaderBookmarkHelper.extractExcerpt(
                    content = chapter.content,
                    paragraphIndex = anchor.paragraph,
                    charOffset = anchor.character
                )
                bookRepository.addBookmark(
                    BookmarkEntity(
                        id = UUID.randomUUID().toString(),
                        bookId = bookId,
                        chapterId = chapter.id,
                        chapterIndex = chapter.chapterIndex,
                        chapterTitle = chapter.title,
                        paragraphIndex = anchor.paragraph,
                        charOffset = anchor.character,
                        scrollOffset = anchor.scroll,
                        excerpt = excerpt
                    )
                )
                _exportMessage.value = "已添加书签"
            }
        }
    }

    fun deleteBookmark(bookmarkId: String) {
        viewModelScope.launch {
            bookRepository.deleteBookmark(bookmarkId)
            _exportMessage.value = "已移除书签"
        }
    }

    fun jumpToBookmark(bookmark: BookmarkEntity) {
        val list = chapters.value
        val targetIdx = ReaderBookmarkHelper.resolveBookmarkTargetIndex(list, bookmark)
        if (targetIdx !in list.indices) return
        val targetChapter = list[targetIdx]
        val targetAnchor = ReadingAnchor(
            paragraph = bookmark.paragraphIndex,
            character = bookmark.charOffset,
            scroll = bookmark.scrollOffset
        )
        _targetPageOnChapterLoad.value = null
        readingPreferencesRepository.saveChapterAnchor(
            bookId = bookId,
            chapterId = targetChapter.id,
            chapterIndex = targetChapter.chapterIndex,
            anchor = targetAnchor
        )
        if (targetIdx != _chapterIndex.value) {
            setChapterIndex(targetIdx)
        }
        _bookmarkJumpSeq.value++
        _tocOpen.value = false
    }

    fun renameChapter(chapterId: String, newTitle: String) {
        val trimmed = newTitle.trim()
        if (trimmed.isBlank()) return
        viewModelScope.launch {
            val chapter = chapters.value.firstOrNull { it.id == chapterId } ?: return@launch
            bookRepository.updateChapter(chapter.copy(title = trimmed))
        }
    }

    fun deleteChapter(chapterId: String) {
        viewModelScope.launch {
            val list = chapters.value
            if (list.none { it.id == chapterId }) return@launch
            bookRepository.deleteChapter(bookId, chapterId)
            val cur = _chapterIndex.value
            val remaining = list.filterNot { it.id == chapterId }
            if (remaining.isNotEmpty()) {
                val newIndex = if (cur >= remaining.size) remaining.lastIndex else cur
                _chapterIndex.value = newIndex
                scheduleProgressSave()
            }
        }
    }

    fun quoteParagraph(text: String, paraIndex: Int? = null) {
        _quotedText.value = text
        _quotedParaIndex.value = paraIndex
    }

    fun clearQuote() {
        _quotedText.value = null
        _quotedParaIndex.value = null
    }

    fun openParagraphComments(
        sort: String = paragraphCommentsSort.value,
        quote: String = paragraphCommentsQuote.value,
        row: Int? = paragraphCommentsRow.value ?: _quotedParaIndex.value
    ) {
        tsukkomi.open(currentChapter.value, sort = sort, quote = quote, row = row)
    }

    fun loadMoreParagraphComments() {
        tsukkomi.loadMore(currentChapter.value)
    }

    fun toggleParagraphReplies(commentId: String) {
        tsukkomi.toggleReplies(commentId)
    }

    fun closeParagraphComments() {
        tsukkomi.close()
    }

    fun updateParagraphCommentDraft(text: String) = tsukkomi.updateCommentDraft(text)

    fun submitParagraphComment() = tsukkomi.submitComment(currentChapter.value)

    fun updateParagraphReplyDraft(commentId: String, text: String) =
        tsukkomi.updateReplyDraft(commentId, text)

    fun submitParagraphReply(commentId: String) = tsukkomi.submitReply(commentId)

    fun likeParagraphComment(commentId: String) = tsukkomi.toggleLikeComment(commentId)

    fun requestAiCommentSuggestions(replyToCommentId: String? = null) {
        tsukkomi.requestAiSuggestions(
            chapterTitle = currentChapter.value?.title.orEmpty(),
            replyToCommentId = replyToCommentId
        )
    }

    fun applyAiCommentSuggestion(suggestion: String, targetCommentId: String? = null) {
        tsukkomi.applyAiSuggestion(suggestion, targetCommentId)
    }

    fun clearAiCommentSuggestions() = tsukkomi.clearAiSuggestions()

    fun clearTsukkomiMessages() = tsukkomi.clearInteractionMessages()

    fun playFromQuotedParagraph() {
        val idx = _quotedParaIndex.value ?: 0
        clearQuote()
        startTts(idx)
    }

    fun scheduleProgressSave() {
        progressJob?.cancel()
        progressJob = viewModelScope.launch {
            delay(600)
            val idx = _chapterIndex.value
            val total = chapters.value.size
            if (idx >= 0 && total > 0) bookRepository.saveProgress(bookId, idx, total)
        }
    }

    // ---- 阅读设置 ----
    fun setFontSize(size: Int) = launchPref { readingPreferencesRepository.setFontSize(size) }
    fun setLineSpacing(m: Float) = launchPref { readingPreferencesRepository.setLineSpacing(m) }
    fun setHorizontalPadding(dp: Int) = launchPref { readingPreferencesRepository.setHorizontalPadding(dp) }
    fun setParagraphSpacing(dp: Int) = launchPref { readingPreferencesRepository.setParagraphSpacing(dp) }
    fun setPageMode(mode: PageMode) = launchPref { readingPreferencesRepository.setPageMode(mode) }
    fun setBgTheme(theme: ReaderBgTheme) = launchPref {
        readingPreferencesRepository.setBgTheme(theme)
        readingPreferencesRepository.setAppThemeMode(
            if (theme == ReaderBgTheme.DARK) AppThemeMode.DARK else AppThemeMode.LIGHT
        )
    }
    fun setSerif(serif: Boolean) = launchPref { readingPreferencesRepository.setSerif(serif) }

    /** 夜间模式快捷切换：浅色 ↔ 深色，并同步应用全局外观 */
    fun toggleNightMode(currentlyDark: Boolean? = null) = launchPref {
        val isDarkNow = currentlyDark ?: (readingPreferencesRepository.current().bgTheme == ReaderBgTheme.DARK)
        val nextBg = if (isDarkNow) ReaderBgTheme.WHITE else ReaderBgTheme.DARK
        readingPreferencesRepository.setBgTheme(nextBg)
        readingPreferencesRepository.setAppThemeMode(
            if (nextBg == ReaderBgTheme.DARK) AppThemeMode.DARK else AppThemeMode.LIGHT
        )
    }

    private fun launchPref(block: suspend () -> Unit) {
        viewModelScope.launch { block() }
    }

    // ---- 导出 ----
    fun exportChapter(uri: Uri?, markdown: Boolean) {
        if (uri == null) return
        val chapter = currentChapter.value ?: return
        if (chapter.content.isBlank()) {
            _exportMessage.value = "当前章节正文为空，无法导出"
            return
        }
        val targetBook = book.value ?: BookEntity(
            id = bookId,
            title = chapter.title,
            author = "",
            coverUri = null,
            sourcePath = "",
            sourceType = BookSourceType.LOCAL_TXT,
            totalChapters = chapters.value.size
        )
        val format = if (markdown) BookExportFormat.MARKDOWN else BookExportFormat.TXT
        viewModelScope.launch {
            try {
                bookRepository.exportChapterToUri(uri, targetBook, chapter, format)
                _exportMessage.value = "已导出 ${format.extension.uppercase()} 文件"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _exportMessage.value = e.message ?: "章节导出失败"
            }
        }
    }
}
