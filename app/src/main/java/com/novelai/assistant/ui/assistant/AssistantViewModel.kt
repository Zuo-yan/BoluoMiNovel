package com.novelai.assistant.ui.assistant

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.novelai.assistant.data.db.AiChatRecordEntity
import com.novelai.assistant.data.db.BookEntity
import com.novelai.assistant.data.db.ChapterEntity
import com.novelai.assistant.data.network.AiClientFactory
import com.novelai.assistant.data.network.ChatMessage
import com.novelai.assistant.data.network.StreamEvent
import com.novelai.assistant.data.repository.AiConfigRepository
import com.novelai.assistant.data.repository.BookRepository
import com.novelai.assistant.data.repository.ChatRepository
import com.novelai.assistant.data.repository.TaskScene
import com.novelai.assistant.data.repository.UsageRepository
import com.novelai.assistant.domain.AiSkills
import com.novelai.assistant.domain.PromptBuilder
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class AssistantViewModel @Inject constructor(
    private val bookRepository: BookRepository,
    private val chatRepository: ChatRepository,
    private val aiConfigRepository: AiConfigRepository,
    private val usageRepository: UsageRepository,
    private val aiClientFactory: AiClientFactory,
    private val retrievalService: com.novelai.assistant.data.rag.RetrievalService,
    private val storyMemoryService: com.novelai.assistant.data.rag.StoryMemoryService,
    private val outlineRepository: com.novelai.assistant.data.repository.OutlineRepository
) : ViewModel() {

    val books: StateFlow<List<BookEntity>> = bookRepository.observeBooks()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val selectedBookId = MutableStateFlow("")
    val currentBookId: StateFlow<String> = selectedBookId.asStateFlow()

    private val _currentBook = MutableStateFlow<BookEntity?>(null)
    val currentBook: StateFlow<BookEntity?> = _currentBook.asStateFlow()

    private val _currentChapter = MutableStateFlow<ChapterEntity?>(null)
    val currentChapter: StateFlow<ChapterEntity?> = _currentChapter.asStateFlow()

    val chatRecords: StateFlow<List<AiChatRecordEntity>> = selectedBookId
        .flatMapLatest { bookId ->
            if (bookId.isBlank()) flowOf(emptyList()) else chatRepository.observeChat(bookId)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _streamingText = MutableStateFlow("")
    val streamingText: StateFlow<String> = _streamingText.asStateFlow()

    private val _generating = MutableStateFlow(false)
    val generating: StateFlow<Boolean> = _generating.asStateFlow()

    private val _pendingQuote = MutableStateFlow<String?>(null)
    val pendingQuote: StateFlow<String?> = _pendingQuote.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    /** 不剧透模式：只召回当前阅读位置之前的章节 */
    private val _spoilerFree = MutableStateFlow(true)
    val spoilerFree: StateFlow<Boolean> = _spoilerFree.asStateFlow()

    /** 最近一次回答参考的章节名 */
    private val _retrievedHint = MutableStateFlow<String?>(null)
    val retrievedHint: StateFlow<String?> = _retrievedHint.asStateFlow()

    fun toggleSpoilerFree() { _spoilerFree.value = !_spoilerFree.value }

    private var generateJob: Job? = null
    private var initializedQuoteKey: String? = null

    fun selectBook(bookId: String) {
        if (bookId.isBlank()) return
        if (bookId == selectedBookId.value && _currentBook.value != null) return
        selectedBookId.value = bookId
        generateJob?.cancel()
        _generating.value = false
        _streamingText.value = ""
        viewModelScope.launch {
            val book = bookRepository.getBook(bookId) ?: return@launch
            _currentBook.value = book
            val chapters = bookRepository.getChapters(bookId)
            _currentChapter.value = if (chapters.isNotEmpty()) {
                chapters.getOrNull(book.currentReadingChapterIndex.coerceIn(0, chapters.lastIndex))
            } else {
                null
            }
        }
    }

    fun setPendingQuote(quote: String?) {
        _pendingQuote.value = quote?.takeIf { it.isNotBlank() }
    }

    fun clearQuote() { _pendingQuote.value = null }

    /**
     * 阅读器划选进入专属伴读页时的初始化方法。
     * 若携带有特定 action（如 AI吐槽、解析深意、情绪总结），自动且仅自动触发一次问答请求。
     */
    fun initializeForQuote(bookId: String, quote: String, action: String) {
        selectBook(bookId)
        if (quote.isNotBlank()) {
            setPendingQuote(quote)
        }
        val key = "$bookId:$quote:$action"
        if (initializedQuoteKey == key) return
        initializedQuoteKey = key

        if (action.isNotBlank()) {
            sendAction(action, quote.takeIf { it.isNotBlank() })
        }
    }

    fun sendAction(action: String, quoteText: String? = null) {
        val q = quoteText ?: _pendingQuote.value
        val prompt = when (action) {
            "AI吐槽", "吐槽", "AI 吐槽" -> PromptBuilder.QUICK_ROAST
            "神评回复" -> "请针对此选段生成3条不同风格的高赞间贴神回复（反转吐槽、生动玩梗、深度共鸣），展现神级读者的幽默与洞察力。"
            "解析深意", "解析", "AI 解析深意" -> PromptBuilder.QUICK_ANALYZE
            "情绪总结", "情绪", "AI 情绪总结" -> PromptBuilder.QUICK_EMOTION
            "剧情伏笔" -> "请结合上下文，分析这段文字中可能隐藏的伏笔与情节走向暗示。"
            "人物心理" -> "请深度剖析这段文字中出场人物的微妙心理反应与潜台词。"
            else -> action
        }
        val skillPrompt = when (action) {
            "AI吐槽", "吐槽", "AI 吐槽", "神评回复" -> AiSkills.COMMENT_SMART_REPLY.systemPrompt
            else -> ""
        }
        send(prompt, customQuote = q, skillPrompt = skillPrompt)
    }

    fun stopGenerating() {
        generateJob?.cancel()
        _generating.value = false
        _streamingText.value = ""
    }

    fun clearChat() {
        val bookId = selectedBookId.value
        if (bookId.isBlank()) return
        viewModelScope.launch { chatRepository.clear(bookId) }
    }

    fun send(question: String, customQuote: String? = null, skillPrompt: String = "") {
        val bookId = selectedBookId.value
        if (bookId.isBlank()) { _error.value = "请先选择一本书"; return }
        val quote = customQuote ?: _pendingQuote.value
        val trimmed = question.trim()
        if (trimmed.isBlank() && quote.isNullOrBlank()) return

        val active = aiConfigRepository.resolveActive(TaskScene.COMPANION)
        if (active == null) {
            _error.value = "尚未配置可用的 AI 提供商，请到「设置」添加"
            return
        }
        val (provider, model) = active
        val effectiveProvider = provider.copy(selectedModel = model)

        generateJob?.cancel()
        generateJob = viewModelScope.launch {
            _error.value = null
            _generating.value = true
            _streamingText.value = ""
            _pendingQuote.value = null

            try {
                val book = _currentBook.value ?: bookRepository.getBook(bookId)
                if (book == null) {
                    _error.value = "无法加载书籍信息，请稍候重试"
                    return@launch
                }
                _currentBook.value = book

                val latestBook = bookRepository.getBook(bookId) ?: book
                val availableChapters = bookRepository.getChapters(bookId)
                _currentChapter.value = if (availableChapters.isEmpty()) null else availableChapters.getOrNull(latestBook.currentReadingChapterIndex.coerceIn(0, availableChapters.lastIndex))
                val chapter = _currentChapter.value

                val history = chatRepository.recentMessages(bookId, 12)
                    .filter { it.role == "user" || it.role == "assistant" }
                    .map { ChatMessage(it.role, it.content) }

                // RAG：段落级 BM25 + 可选 Embedding 混合检索（不剧透模式下只召回已读部分）
                val query = if (quote.isNullOrBlank()) trimmed else "$quote $trimmed"
                val retrieved = runCatching {
                    retrievalService.retrieveSnippets(
                        bookId = bookId,
                        query = query,
                        topK = 5,
                        spoilerFree = _spoilerFree.value,
                        currentChapterIndex = chapter?.chapterIndex
                    )
                }.getOrDefault(emptyList())
                val visibleChapters = availableChapters.filter {
                    it.content.isNotBlank() &&
                        (!_spoilerFree.value || chapter == null || it.chapterIndex <= chapter.chapterIndex)
                }
                val chapterSummaries = runCatching {
                    storyMemoryService.getValidSummaryMap(bookId, visibleChapters)
                }.getOrDefault(emptyMap())
                val outline = if (_spoilerFree.value) null else {
                    runCatching { outlineRepository.getOutline(bookId) }.getOrNull()
                }
                _retrievedHint.value = retrieved.takeIf { it.isNotEmpty() }?.let { items ->
                    val suffix = if (items.any { it.usedEmbedding }) "（语义混合）" else ""
                    items.joinToString("、") { it.chapter.title } + suffix
                }

                val userContentToSave = QuotePromptCodec.encode(quote, trimmed)

                chatRepository.save(
                    AiChatRecordEntity(
                        id = UUID.randomUUID().toString(),
                        bookId = bookId,
                        chapterId = chapter?.id,
                        role = "user",
                        content = userContentToSave
                    )
                )

                val messages = PromptBuilder.companionMessages(
                    book = book,
                    currentChapter = chapter,
                    history = history,
                    question = trimmed.ifBlank { "请解析上面的划线选段" },
                    quotedText = quote,
                    spoilerFree = _spoilerFree.value,
                    skillPrompt = skillPrompt,
                    retrievedSnippets = retrieved,
                    recentChapters = visibleChapters,
                    chapterSummaries = chapterSummaries,
                    outline = outline
                )

                val builder = StringBuilder()
                var promptTokens = 0L
                var completionTokens = 0L

                aiClientFactory.clientFor(effectiveProvider.kind)
                    .streamChat(effectiveProvider, messages, effectiveProvider.maxTokens, effectiveProvider.temperature)
                    .collect { event ->
                        when (event) {
                            is StreamEvent.Delta -> {
                                builder.append(event.text)
                                _streamingText.value = builder.toString()
                            }
                            is StreamEvent.Usage -> {
                                promptTokens = maxOf(promptTokens, event.promptTokens)
                                completionTokens = maxOf(completionTokens, event.completionTokens)
                            }
                            is StreamEvent.Error -> _error.value = event.message
                            is StreamEvent.Done -> Unit
                        }
                    }

                usageRepository.add(promptTokens, completionTokens)

                val full = builder.toString()
                if (full.isNotBlank()) {
                    chatRepository.save(
                        AiChatRecordEntity(
                            id = UUID.randomUUID().toString(),
                            bookId = bookId,
                            chapterId = chapter?.id,
                            role = "assistant",
                            content = full,
                            modelUsed = model
                        )
                    )
                } else if (_error.value == null) {
                    _error.value = "未收到任何回复内容"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                _error.value = "生成中断：${t.message ?: t.javaClass.simpleName}"
            } finally {
                _streamingText.value = ""
                _generating.value = false
            }
        }
    }
}
