package com.novelai.assistant.ui.creation

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.novelai.assistant.data.db.BookEntity
import com.novelai.assistant.data.db.CreationMessageEntity
import com.novelai.assistant.data.db.CreationMode
import com.novelai.assistant.data.db.CreationProjectEntity
import com.novelai.assistant.data.db.CreationReferenceEntity
import com.novelai.assistant.data.db.ReferenceRole
import com.novelai.assistant.data.db.ReferenceSourceType
import com.novelai.assistant.data.importer.ReferenceDocumentParser
import com.novelai.assistant.data.network.AiClientFactory
import com.novelai.assistant.data.network.ChatMessage
import com.novelai.assistant.data.network.StreamEvent
import com.novelai.assistant.data.repository.AiConfigRepository
import com.novelai.assistant.data.repository.BookExcerptScope
import com.novelai.assistant.data.repository.BookRepository
import com.novelai.assistant.data.repository.CreationRepository
import com.novelai.assistant.data.repository.PublishedBookTarget
import com.novelai.assistant.data.repository.TaskScene
import com.novelai.assistant.data.repository.UsageRepository
import com.novelai.assistant.domain.ContinuationLengthMode
import com.novelai.assistant.domain.CreationCodec
import com.novelai.assistant.domain.CreationContextSnapshot
import com.novelai.assistant.domain.CreationPromptBuilder
import com.novelai.assistant.domain.OutlineBeatCodec
import com.novelai.assistant.domain.StoryProposal
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

/**
 * AI 助手「从零创作」工作台 ViewModel：
 * 管理多创作项目、参考资料上传与挂载、共创讨论 / AI 提案 / 主题直写三种创作流，
 * 以及第一章生成与一键建书入书架联动。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class CreationViewModel @Inject constructor(
    private val creationRepository: CreationRepository,
    private val bookRepository: BookRepository,
    private val referenceParser: ReferenceDocumentParser,
    private val aiConfigRepository: AiConfigRepository,
    private val aiClientFactory: AiClientFactory,
    private val usageRepository: UsageRepository
) : ViewModel() {

    val projects: StateFlow<List<CreationProjectEntity>> = creationRepository.observeProjects()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val bookshelfBooks: StateFlow<List<BookEntity>> = bookRepository.observeBooks()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _selectedProjectId = MutableStateFlow("")
    val selectedProjectId: StateFlow<String> = _selectedProjectId.asStateFlow()

    val currentProject: StateFlow<CreationProjectEntity?> = _selectedProjectId
        .flatMapLatest { id ->
            if (id.isBlank()) flowOf(null) else creationRepository.observeProject(id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val messages: StateFlow<List<CreationMessageEntity>> = _selectedProjectId
        .flatMapLatest { id ->
            if (id.isBlank()) flowOf(emptyList()) else creationRepository.observeMessages(id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val references: StateFlow<List<CreationReferenceEntity>> = _selectedProjectId
        .flatMapLatest { id ->
            if (id.isBlank()) flowOf(emptyList()) else creationRepository.observeReferences(id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val activeOutlineModelLabel: StateFlow<String> = combine(
        aiConfigRepository.providers,
        aiConfigRepository.outlineRoute,
        aiConfigRepository.continuationRoute
    ) { _, _, _ -> formatModelLabel(TaskScene.OUTLINE, TaskScene.CONTINUATION, TaskScene.COMPANION) }
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5000),
            formatModelLabel(TaskScene.OUTLINE, TaskScene.CONTINUATION, TaskScene.COMPANION)
        )

    val activeWriteModelLabel: StateFlow<String> = combine(
        aiConfigRepository.providers,
        aiConfigRepository.continuationRoute,
        aiConfigRepository.companionRoute
    ) { _, _, _ -> formatModelLabel(TaskScene.CONTINUATION, TaskScene.OUTLINE, TaskScene.COMPANION) }
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5000),
            formatModelLabel(TaskScene.CONTINUATION, TaskScene.OUTLINE, TaskScene.COMPANION)
        )

    private val _discussionStreamingText = MutableStateFlow("")
    val discussionStreamingText: StateFlow<String> = _discussionStreamingText.asStateFlow()

    private val _discussionGenerating = MutableStateFlow(false)
    val discussionGenerating: StateFlow<Boolean> = _discussionGenerating.asStateFlow()

    private val _chapterStreamingText = MutableStateFlow("")
    val chapterStreamingText: StateFlow<String> = _chapterStreamingText.asStateFlow()

    private val _chapterGenerating = MutableStateFlow(false)
    val chapterGenerating: StateFlow<Boolean> = _chapterGenerating.asStateFlow()

    private val _autoPipelineStage = MutableStateFlow<String?>(null)
    val autoPipelineStage: StateFlow<String?> = _autoPipelineStage.asStateFlow()

    private val _importingReference = MutableStateFlow(false)
    val importingReference: StateFlow<Boolean> = _importingReference.asStateFlow()

    private val _publishingBook = MutableStateFlow(false)
    val publishingBook: StateFlow<Boolean> = _publishingBook.asStateFlow()

    private val _compressingMemory = MutableStateFlow(false)
    val compressingMemory: StateFlow<Boolean> = _compressingMemory.asStateFlow()

    private val activeOutlineContextLimit: StateFlow<Int?> = combine(
        aiConfigRepository.providers,
        aiConfigRepository.outlineRoute,
        aiConfigRepository.continuationRoute
    ) { _, _, _ ->
        val resolved = resolveChatProvider(TaskScene.OUTLINE, TaskScene.CONTINUATION, TaskScene.COMPANION)
        resolved?.first?.let { provider ->
            provider.capability?.takeIf { it.matches(provider) }?.context
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val contextSnapshot: StateFlow<CreationContextSnapshot> = combine(
        currentProject,
        references,
        messages,
        activeOutlineContextLimit
    ) { project, refs, msgs, ctxLimit ->
        CreationPromptBuilder.inspectContext(
            project = project,
            references = refs,
            allMessages = msgs,
            modelContextLimit = ctxLimit
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), CreationContextSnapshot())

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private var discussionJob: Job? = null
    private var chapterJob: Job? = null
    private var pipelineJob: Job? = null
    private var memoryJob: Job? = null

    init {
        viewModelScope.launch {
            projects.collect { list ->
                val curId = _selectedProjectId.value
                if (list.isEmpty()) {
                    _selectedProjectId.value = ""
                } else if (curId.isBlank() || list.none { it.id == curId }) {
                    _selectedProjectId.value = list.first().id
                }
            }
        }
    }

    fun dismissError() { _error.value = null }
    fun dismissStatusMessage() { _statusMessage.value = null }

    fun decodeQuickOptions(rawJson: String): List<String> =
        creationRepository.decodeQuickOptions(rawJson)

    fun decodeProposals(rawJson: String): List<StoryProposal> =
        creationRepository.decodeProposals(rawJson)

    fun selectProject(projectId: String) {
        if (projectId.isBlank() || projectId == _selectedProjectId.value) return
        stopAllGeneration()
        _selectedProjectId.value = projectId
        _error.value = null
    }

    fun createNewProject(initialMode: CreationMode = CreationMode.CO_CREATE) {
        stopAllGeneration()
        viewModelScope.launch {
            val created = creationRepository.createProject(mode = initialMode)
            _selectedProjectId.value = created.id
            _statusMessage.value = "已新建创作项目"
        }
    }

    fun deleteProject(projectId: String) {
        viewModelScope.launch {
            if (projectId == _selectedProjectId.value) {
                stopAllGeneration()
            }
            val remaining = projects.value.filterNot { it.id == projectId }
            creationRepository.deleteProject(projectId)
            if (_selectedProjectId.value == projectId) {
                _selectedProjectId.value = remaining.firstOrNull()?.id.orEmpty()
            }
            _statusMessage.value = "已删除创作项目"
        }
    }

    fun updateMode(mode: CreationMode) {
        viewModelScope.launch {
            val project = ensureActiveProject(defaultMode = mode)
            if (project.mode != mode) {
                creationRepository.updateProject(project.copy(mode = mode))
            }
        }
    }

    fun updateThemeAndGenres(themePrompt: String, genreTags: String) {
        viewModelScope.launch {
            val project = ensureActiveProject(defaultMode = CreationMode.FREE_THEME)
            if (project.themePrompt != themePrompt || project.genreTags != genreTags) {
                creationRepository.updateProject(
                    project.copy(themePrompt = themePrompt, genreTags = genreTags)
                )
            }
        }
    }

    fun updateTitle(title: String) {
        val clean = title.trim()
        if (clean.isBlank()) return
        viewModelScope.launch {
            val project = ensureActiveProject()
            creationRepository.updateTitle(project.id, clean)
            if (!project.linkedBookId.isNullOrBlank()) {
                bookRepository.updateBookTitle(project.linkedBookId, clean)
            }
            _statusMessage.value = "已重命名为《$clean》"
        }
    }

    fun renameProject(projectId: String, title: String) {
        val clean = title.trim()
        if (clean.isBlank()) return
        viewModelScope.launch {
            val updated = creationRepository.updateTitle(projectId, clean)
            if (updated != null && !updated.linkedBookId.isNullOrBlank()) {
                bookRepository.updateBookTitle(updated.linkedBookId, clean)
            }
            _statusMessage.value = "已重命名为《$clean》"
        }
    }

    fun updateLengthMode(lengthMode: ContinuationLengthMode) {
        viewModelScope.launch {
            val project = ensureActiveProject()
            creationRepository.updateProject(project.copy(lengthModeId = lengthMode.id))
        }
    }

    fun updateContextWindowMessages(limit: Int) {
        viewModelScope.launch {
            val project = ensureActiveProject()
            val updated = creationRepository.updateContextWindowMessages(project.id, limit)
            if (updated != null) {
                _statusMessage.value = "近期直传对话窗口已调为 ${updated.contextWindowMessages} 条"
            }
        }
    }

    fun updateConversationSummaryManual(summary: String) {
        viewModelScope.launch {
            val project = ensureActiveProject()
            creationRepository.updateConversationSummary(project.id, summary)
            _statusMessage.value = if (summary.isBlank()) "已清空早期共识记忆" else "已更新早期共识记忆"
        }
    }

    /**
     * 将超出当前近期对话窗口的较早聊天记录，自动浓缩写入 project.conversationSummary，
     * 避免聊到几十轮后前文核心决定滑出窗口被遗忘。
     */
    fun compressEarlierHistoryNow(silent: Boolean = false) {
        val projectId = _selectedProjectId.value
        if (projectId.isBlank() || _compressingMemory.value) return
        val active = resolveChatProvider(TaskScene.COMPANION, TaskScene.OUTLINE, TaskScene.CONTINUATION)
        if (active == null) {
            if (!silent) _error.value = "尚未配置可用的 AI 模型，无法浓缩记忆"
            return
        }
        memoryJob?.cancel()
        memoryJob = viewModelScope.launch {
            _compressingMemory.value = true
            try {
                val project = creationRepository.getProject(projectId) ?: return@launch
                val allMsgs = creationRepository.getAllMessages(projectId)
                val limit = project.contextWindowMessages.coerceIn(8, 60)
                val overflowCount = (allMsgs.size - limit).coerceAtLeast(0)
                val overflow = if (overflowCount > 0) {
                    allMsgs.take(overflowCount)
                } else {
                    allMsgs
                }
                if (overflow.isEmpty()) {
                    if (!silent) _statusMessage.value = "当前暂无可浓缩的对话记录"
                    return@launch
                }
                val promptMsgs = CreationPromptBuilder.compressHistoryMessages(
                    project = project,
                    existingSummary = project.conversationSummary,
                    overflowMessages = overflow
                )
                val (reply, _) = streamModelReply(
                    active = active,
                    messages = promptMsgs,
                    minMaxTokens = 1024,
                    onDelta = {}
                )
                val cleaned = reply.trim()
                if (cleaned.isNotBlank()) {
                    creationRepository.updateConversationSummary(project.id, cleaned)
                    if (!silent) {
                        _statusMessage.value = "已浓缩 ${overflow.size} 条早期讨论到长期共识记忆"
                    }
                } else if (!silent) {
                    _error.value = "浓缩记忆未返回内容，请重试"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                if (!silent) _error.value = "浓缩早期记忆失败：${t.message ?: t.javaClass.simpleName}"
            } finally {
                _compressingMemory.value = false
            }
        }
    }

    fun updateFirstChapterDraft(title: String, content: String) {
        viewModelScope.launch {
            val project = ensureActiveProject()
            creationRepository.updateProject(
                project.copy(
                    firstChapterTitle = title.trim(),
                    firstChapterDraft = content
                )
            )
            _statusMessage.value = "第一章草稿已保存"
        }
    }

    fun saveManualOutline(title: String, masterOutline: String, upcomingPlan: String) {
        viewModelScope.launch {
            val project = ensureActiveProject()
            val resolvedTitle = title.trim().ifBlank { project.title }
            val firstBeatTitle = OutlineBeatCodec.parseBeats(upcomingPlan).firstOrNull()?.chapterTitle
            creationRepository.updateProject(
                project.copy(
                    title = resolvedTitle,
                    masterOutline = masterOutline.trim(),
                    upcomingPlan = upcomingPlan.trim(),
                    firstChapterTitle = project.firstChapterTitle.ifBlank { firstBeatTitle.orEmpty() }
                )
            )
            if (resolvedTitle.isNotBlank() && resolvedTitle != project.title && !project.linkedBookId.isNullOrBlank()) {
                bookRepository.updateBookTitle(project.linkedBookId, resolvedTitle)
            }
            _statusMessage.value = "作品大纲与分章细纲已保存"
        }
    }

    fun adoptOutlineFromMessage(
        title: String?,
        masterOutline: String?,
        upcomingPlan: String?
    ) {
        viewModelScope.launch {
            val project = ensureActiveProject()
            val resolvedTitle = title?.trim()?.takeIf { it.isNotBlank() } ?: project.title
            val resolvedMaster = masterOutline?.trim()?.takeIf { it.isNotBlank() } ?: project.masterOutline
            val resolvedPlan = upcomingPlan?.trim()?.takeIf { it.isNotBlank() } ?: project.upcomingPlan
            val firstBeatTitle = OutlineBeatCodec.parseBeats(resolvedPlan).firstOrNull()?.chapterTitle
            creationRepository.updateProject(
                project.copy(
                    title = resolvedTitle,
                    masterOutline = resolvedMaster,
                    upcomingPlan = resolvedPlan,
                    firstChapterTitle = project.firstChapterTitle.ifBlank { firstBeatTitle.orEmpty() }
                )
            )
            if (resolvedTitle.isNotBlank() && resolvedTitle != project.title && !project.linkedBookId.isNullOrBlank()) {
                bookRepository.updateBookTitle(project.linkedBookId, resolvedTitle)
            }
            _statusMessage.value = "已采纳为当前作品大纲，可直接生成第一章"
        }
    }

    fun clearDiscussionMessages() {
        discussionJob?.cancel()
        _discussionGenerating.value = false
        _discussionStreamingText.value = ""
        val projectId = _selectedProjectId.value
        if (projectId.isBlank()) return
        viewModelScope.launch {
            creationRepository.clearMessages(projectId)
            _statusMessage.value = "已清空当前项目对话记录"
        }
    }

    fun stopAllGeneration() {
        discussionJob?.cancel()
        chapterJob?.cancel()
        pipelineJob?.cancel()
        _discussionGenerating.value = false
        _discussionStreamingText.value = ""
        _chapterGenerating.value = false
        _chapterStreamingText.value = ""
        _autoPipelineStage.value = null
    }

    /** 共创讨论：向 AI 发送设定/问题，获得提问与可点选剧情方向 */
    fun sendDiscussion(input: String) {
        val trimmed = input.trim()
        if (trimmed.isBlank()) return
        launchChatInteraction(
            mode = CreationMode.CO_CREATE,
            userDisplayContent = trimmed,
            autoTitleSeed = trimmed
        ) { project, refs, history ->
            CreationPromptBuilder.discussionMessages(
                project = project,
                references = refs,
                history = history,
                userMessage = trimmed,
                requestSynthesizeOutline = false
            )
        }
    }

    /** 共创讨论一键整理定稿：汇总讨论 + 参考资料输出书名、总纲与 6~8 章细纲 */
    fun synthesizeOutline() {
        launchChatInteraction(
            mode = CreationMode.CO_CREATE,
            userDisplayContent = "请综合我们的讨论、题材灵感与参考资料，帮我定稿书名、主线总纲和前 6~8 章分章细纲。"
        ) { project, refs, history ->
            CreationPromptBuilder.discussionMessages(
                project = project,
                references = refs,
                history = history,
                userMessage = "",
                requestSynthesizeOutline = true
            )
        }
    }

    /** AI 提案模式：一次性生成 3 套差异鲜明的剧情走向方案 */
    fun requestProposals(customHint: String = "") {
        val hint = customHint.trim()
        val display = if (hint.isNotBlank()) {
            hint
        } else {
            "请根据当前灵感与参考资料，帮我构思 3 套不同风格和走向的小说开篇提案。"
        }
        launchChatInteraction(
            mode = CreationMode.AI_PROPOSAL,
            userDisplayContent = display,
            autoTitleSeed = hint.takeIf { it.isNotBlank() }
        ) { project, refs, history ->
            CreationPromptBuilder.proposalMessages(
                project = project,
                references = refs,
                history = history,
                userHint = hint
            )
        }
    }

    /** 采纳某套 AI 提案并扩写定稿为完整双层大纲 */
    fun adoptProposal(proposal: StoryProposal, generateOutline: Boolean = true) {
        if (!generateOutline) {
            viewModelScope.launch {
                val project = ensureActiveProject(CreationMode.CO_CREATE)
                creationRepository.updateProject(
                    project.copy(
                        title = proposal.title.ifBlank { project.title },
                        themePrompt = buildString {
                            append(proposal.pitch)
                            if (proposal.protagonist.isNotBlank()) append("；主角：${proposal.protagonist}")
                        },
                        mode = CreationMode.CO_CREATE
                    )
                )
            }
            sendDiscussion("我选定《${proposal.title}》（${proposal.pitch}）这个方向，请基于它继续和我深入打磨主角与前几章走向。")
            return
        }

        launchChatInteraction(
            mode = CreationMode.AI_PROPOSAL,
            userDisplayContent = "我采纳方案《${proposal.title}》（${proposal.pitch}），请为我扩写定稿全书总纲与前 6~8 章细纲。",
            autoApplyReturnedOutline = true,
            beforeRequest = { project ->
                val updated = project.copy(
                    title = proposal.title.ifBlank { project.title },
                    themePrompt = project.themePrompt.ifBlank { proposal.pitch }
                )
                creationRepository.updateProject(updated)
                updated
            }
        ) { project, refs, _ ->
            CreationPromptBuilder.adoptProposalOutlineMessages(
                project = project,
                proposal = proposal,
                references = refs
            )
        }
    }

    /**
     * 主题直写 / 自由发挥：
     * 仅需给一个主题（甚至可留空配合参考资料由 AI 自由脑洞），一键构思完整大纲并可选连续直写第一章正文。
     */
    fun generateFromTheme(
        theme: String,
        genreTags: String,
        preferredTitle: String = "",
        autoWriteFirstChapter: Boolean = false
    ) = runFreeThemeCreate(
        theme = theme,
        genreTags = genreTags,
        autoWriteFirstChapter = autoWriteFirstChapter,
        preferredTitle = preferredTitle
    )

    fun runFreeThemeCreate(
        theme: String,
        genreTags: String,
        autoWriteFirstChapter: Boolean,
        preferredTitle: String = ""
    ) {
        val active = resolveChatProvider(TaskScene.OUTLINE, TaskScene.CONTINUATION, TaskScene.COMPANION)
        if (active == null) {
            _error.value = "尚未配置可用的 AI 模型，请先到「设置」添加"
            return
        }
        stopAllGeneration()
        pipelineJob = viewModelScope.launch {
            _error.value = null
            _discussionGenerating.value = true
            _discussionStreamingText.value = ""
            _autoPipelineStage.value = if (autoWriteFirstChapter) {
                "第 1/2 步：AI 正在自由构思书名、主线总纲与前 6~8 章细纲…"
            } else {
                "AI 正在自由构思书名与双层大纲…"
            }
            try {
                val base = ensureActiveProject(CreationMode.FREE_THEME)
                val cleanTheme = theme.trim()
                val cleanTags = genreTags.trim()
                val cleanPreferredTitle = preferredTitle.trim()
                    .replace(Regex("""^[《「"']+|[》」"']+$"""), "")
                    .trim()
                val initialTitle = when {
                    cleanPreferredTitle.isNotBlank() -> cleanPreferredTitle
                    CreationRepository.isDefaultProjectTitle(base.title) ->
                        CreationRepository.deriveAutoProjectTitle(cleanTheme).ifBlank { base.title }
                    else -> base.title
                }
                val project = base.copy(
                    title = initialTitle,
                    mode = CreationMode.FREE_THEME,
                    themePrompt = cleanTheme,
                    genreTags = cleanTags
                )
                creationRepository.updateProject(project)
                if (cleanPreferredTitle.isNotBlank() && !project.linkedBookId.isNullOrBlank()) {
                    bookRepository.updateBookTitle(project.linkedBookId, cleanPreferredTitle)
                }

                val refs = creationRepository.getEnabledReferences(project.id)
                val userPromptSummary = buildString {
                    append("【主题自由发挥】")
                    if (cleanPreferredTitle.isNotBlank()) append("《$cleanPreferredTitle》 · ")
                    append(cleanTheme.ifBlank { "完全由 AI 自由发挥高概念原创脑洞" })
                    if (cleanTags.isNotBlank()) append("（题材：$cleanTags）")
                }
                creationRepository.saveMessage(
                    CreationMessageEntity(
                        id = UUID.randomUUID().toString(),
                        projectId = project.id,
                        role = "user",
                        content = userPromptSummary
                    )
                )

                val messages = CreationPromptBuilder.freeThemePackageMessages(
                    project = project,
                    theme = cleanTheme,
                    genreTags = cleanTags,
                    references = refs,
                    preferredTitle = cleanPreferredTitle
                )
                val (rawReply, modelLabel) = streamModelReply(
                    active = active,
                    messages = messages,
                    minMaxTokens = 4096,
                    onDelta = { partial ->
                        _discussionStreamingText.value = CreationCodec.stripStreamingTags(partial)
                    }
                )
                val parsed = CreationCodec.parse(rawReply)
                val displayText = parsed.displayContent.ifBlank {
                    if (!parsed.proposedTitle.isNullOrBlank() || !parsed.proposedMasterOutline.isNullOrBlank()) {
                        "已为您完成自由构思与大纲编排。"
                    } else {
                        ""
                    }
                }
                if (displayText.isNotBlank()) {
                    creationRepository.saveMessage(
                        CreationMessageEntity(
                            id = UUID.randomUUID().toString(),
                            projectId = project.id,
                            role = "assistant",
                            content = displayText,
                            quickOptionsJson = creationRepository.encodeQuickOptions(parsed.directions),
                            proposalsJson = creationRepository.encodeProposals(parsed.proposals),
                            proposedTitle = parsed.proposedTitle,
                            proposedMasterOutline = parsed.proposedMasterOutline,
                            proposedUpcomingPlan = parsed.proposedUpcomingPlan,
                            modelUsed = modelLabel
                        )
                    )
                }

                val firstBeatTitle = OutlineBeatCodec.parseBeats(parsed.proposedUpcomingPlan.orEmpty())
                    .firstOrNull()?.chapterTitle
                val resolvedTitle = when {
                    cleanPreferredTitle.isNotBlank() -> cleanPreferredTitle
                    !parsed.proposedTitle.isNullOrBlank() -> parsed.proposedTitle
                    !CreationRepository.isDefaultProjectTitle(project.title) -> project.title
                    else -> CreationRepository.deriveAutoProjectTitle(cleanTheme).ifBlank { "AI 原创灵感" }
                }
                val updatedProject = project.copy(
                    title = resolvedTitle,
                    masterOutline = parsed.proposedMasterOutline ?: project.masterOutline,
                    upcomingPlan = parsed.proposedUpcomingPlan ?: project.upcomingPlan,
                    firstChapterTitle = firstBeatTitle ?: project.firstChapterTitle
                )
                creationRepository.updateProject(updatedProject)
                if (resolvedTitle.isNotBlank() && !updatedProject.linkedBookId.isNullOrBlank()) {
                    bookRepository.updateBookTitle(updatedProject.linkedBookId, resolvedTitle)
                }
                _discussionGenerating.value = false
                _discussionStreamingText.value = ""

                if (autoWriteFirstChapter) {
                    _autoPipelineStage.value = "第 2/2 步：正在按大纲与文风规则直写第一章正文…"
                    generateFirstChapterInternal(
                        projectSnapshot = updatedProject,
                        extraInstruction = ""
                    )
                } else {
                    _statusMessage.value = "自由构思大纲已生成，可微调或直接生成第一章"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                _error.value = "自由创作失败：${t.message ?: t.javaClass.simpleName}"
            } finally {
                _discussionGenerating.value = false
                _discussionStreamingText.value = ""
                _autoPipelineStage.value = null
            }
        }
    }

    /** 根据当前大纲与参考资料，流式创作第一章正文 */
    fun generateFirstChapter(extraInstruction: String = "") {
        chapterJob?.cancel()
        chapterJob = viewModelScope.launch {
            val project = ensureActiveProject()
            if (project.masterOutline.isBlank() &&
                project.upcomingPlan.isBlank() &&
                project.themePrompt.isBlank() &&
                references.value.none { it.enabled } &&
                extraInstruction.isBlank()
            ) {
                _error.value = "请先填写主题灵感、上传参考资料，或先讨论生成大纲后再写第一章"
                return@launch
            }
            _autoPipelineStage.value = "正在从零撰写第一章正文…"
            try {
                generateFirstChapterInternal(project, extraInstruction)
            } finally {
                _autoPipelineStage.value = null
            }
        }
    }

    private suspend fun generateFirstChapterInternal(
        projectSnapshot: CreationProjectEntity,
        extraInstruction: String
    ) {
        val active = resolveChatProvider(TaskScene.CONTINUATION, TaskScene.OUTLINE, TaskScene.COMPANION)
        if (active == null) {
            _error.value = "尚未配置可用的 AI 模型，请先到「设置」添加"
            return
        }
        _error.value = null
        _chapterGenerating.value = true
        _chapterStreamingText.value = ""
        try {
            val refs = creationRepository.getEnabledReferences(projectSnapshot.id)
            val lengthMode = ContinuationLengthMode.fromId(projectSnapshot.lengthModeId)
            val messages = CreationPromptBuilder.firstChapterMessages(
                project = projectSnapshot,
                references = refs,
                lengthMode = lengthMode,
                extraInstruction = extraInstruction
            )
            val (rawText, _) = streamModelReply(
                active = active,
                messages = messages,
                minMaxTokens = lengthMode.minMaxTokens,
                onDelta = { partial ->
                    _chapterStreamingText.value = partial
                }
            )
            val trimmed = rawText.trim()
            if (trimmed.isNotBlank()) {
                val firstBeatTitle = OutlineBeatCodec.parseBeats(projectSnapshot.upcomingPlan)
                    .firstOrNull()?.chapterTitle
                val chapterTitle = projectSnapshot.firstChapterTitle.ifBlank {
                    firstBeatTitle ?: "第1章 初章"
                }
                val latest = creationRepository.getProject(projectSnapshot.id) ?: projectSnapshot
                creationRepository.updateProject(
                    latest.copy(
                        firstChapterTitle = chapterTitle,
                        firstChapterDraft = trimmed
                    )
                )
                _statusMessage.value = "第一章正文已生成（${trimmed.length} 字），可直接入书架"
            } else if (_error.value == null) {
                _error.value = "未收到第一章正文内容，请重试"
            }
        } catch (e: CancellationException) {
            val partial = _chapterStreamingText.value.trim()
            if (partial.isNotBlank()) {
                val latest = creationRepository.getProject(projectSnapshot.id) ?: projectSnapshot
                creationRepository.updateProject(latest.copy(firstChapterDraft = partial))
            }
            throw e
        } catch (t: Throwable) {
            _error.value = "第一章生成失败：${t.message ?: t.javaClass.simpleName}"
        } finally {
            _chapterGenerating.value = false
            _chapterStreamingText.value = ""
        }
    }

    /** 上传本地 TXT / MD / EPUB 作为参考资料 */
    fun importReferenceFile(uri: Uri?, role: ReferenceRole = ReferenceRole.PLOT_MATERIAL) {
        if (uri == null) return
        viewModelScope.launch {
            _importingReference.value = true
            _error.value = null
            try {
                val project = ensureActiveProject()
                val parsed = referenceParser.parseFromUri(uri).getOrElse { err ->
                    _error.value = err.message ?: "读取参考文件失败"
                    return@launch
                }
                creationRepository.addReference(
                    projectId = project.id,
                    name = parsed.fileName,
                    sourceType = ReferenceSourceType.LOCAL_FILE,
                    role = role,
                    content = parsed.content
                )
                _statusMessage.value = if (parsed.wasTruncated) {
                    "已导入「${parsed.fileName}」（超长已截取前 12 万字，注入时按相关度智能节选）"
                } else {
                    "已导入参考资料「${parsed.fileName}」（${parsed.content.length} 字）"
                }
            } finally {
                _importingReference.value = false
            }
        }
    }

    /** 添加粘贴或手写的设定笔记 */
    fun addManualReference(name: String, content: String, role: ReferenceRole) {
        val cleanContent = content.trim()
        if (cleanContent.isBlank()) {
            _error.value = "参考资料内容不能为空"
            return
        }
        viewModelScope.launch {
            val project = ensureActiveProject()
            val resolvedName = name.trim().ifBlank { "${role.label}笔记" }
            creationRepository.addReference(
                projectId = project.id,
                name = resolvedName,
                sourceType = ReferenceSourceType.MANUAL_NOTE,
                role = role,
                content = cleanContent
            )
            _statusMessage.value = "已添加「$resolvedName」（${cleanContent.length} 字）"
        }
    }

    /** 引用书架已有书籍片段（前 3 章文风样本或大纲梗概） */
    fun importBookReference(
        bookId: String,
        scope: BookExcerptScope,
        role: ReferenceRole
    ) {
        viewModelScope.launch {
            _importingReference.value = true
            try {
                val project = ensureActiveProject()
                val (name, content) = creationRepository.buildBookExcerptReference(bookId, scope)
                    .getOrElse { err ->
                        _error.value = err.message ?: "提取书籍片段失败"
                        return@launch
                    }
                creationRepository.addReference(
                    projectId = project.id,
                    name = name,
                    sourceType = ReferenceSourceType.BOOK_EXCERPT,
                    role = role,
                    content = content,
                    sourceBookId = bookId
                )
                _statusMessage.value = "已引用《$name》"
            } finally {
                _importingReference.value = false
            }
        }
    }

    fun toggleReferenceEnabled(ref: CreationReferenceEntity) {
        viewModelScope.launch {
            creationRepository.setReferenceEnabled(ref.id, !ref.enabled)
        }
    }

    fun cycleReferenceRole(ref: CreationReferenceEntity) {
        val entries = ReferenceRole.entries
        val next = entries[(entries.indexOf(ref.role) + 1) % entries.size]
        viewModelScope.launch {
            creationRepository.setReferenceRole(ref.id, next)
        }
    }

    fun deleteReference(refId: String) {
        viewModelScope.launch {
            creationRepository.deleteReference(refId)
        }
    }

    /** 一键建书入书架，并回调通知跳转阅读器或续写工作台 */
    fun publishToBookshelf(onPublished: (PublishedBookTarget) -> Unit) {
        val projectId = _selectedProjectId.value
        if (projectId.isBlank()) {
            _error.value = "请先创建作品并生成第一章正文"
            return
        }
        if (_publishingBook.value) return
        viewModelScope.launch {
            _publishingBook.value = true
            _error.value = null
            try {
                val target = creationRepository.publishProjectToBookshelf(projectId)
                    .getOrElse { err ->
                        _error.value = err.message ?: "入书架失败"
                        return@launch
                    }
                _statusMessage.value = if (target.isNewlyCreated) {
                    "已将《${target.bookTitle}》加入书架，并同步了大纲与细纲"
                } else {
                    "已同步更新书架中的《${target.bookTitle}》"
                }
                onPublished(target)
            } finally {
                _publishingBook.value = false
            }
        }
    }

    private fun launchChatInteraction(
        mode: CreationMode,
        userDisplayContent: String,
        autoApplyReturnedOutline: Boolean = false,
        autoTitleSeed: String? = null,
        beforeRequest: (suspend (CreationProjectEntity) -> CreationProjectEntity)? = null,
        buildMessages: suspend (
            project: CreationProjectEntity,
            refs: List<CreationReferenceEntity>,
            history: List<ChatMessage>
        ) -> List<ChatMessage>
    ) {
        val active = resolveChatProvider(TaskScene.OUTLINE, TaskScene.CONTINUATION, TaskScene.COMPANION)
        if (active == null) {
            _error.value = "尚未配置可用的 AI 模型，请先到「设置」添加"
            return
        }
        discussionJob?.cancel()
        discussionJob = viewModelScope.launch {
            _error.value = null
            _discussionGenerating.value = true
            _discussionStreamingText.value = ""
            try {
                var project = ensureActiveProject(mode)
                if (project.mode != mode) {
                    project = project.copy(mode = mode)
                    creationRepository.updateProject(project)
                }
                if (beforeRequest != null) {
                    project = beforeRequest(project)
                }
                val seed = autoTitleSeed?.trim().orEmpty()
                if (seed.isNotBlank() && CreationRepository.isDefaultProjectTitle(project.title)) {
                    val derivedTitle = CreationRepository.deriveAutoProjectTitle(seed)
                    if (derivedTitle.isNotBlank()) {
                        project = creationRepository.updateTitle(project.id, derivedTitle)
                            ?: project.copy(title = derivedTitle)
                    }
                }

                val windowLimit = project.contextWindowMessages.coerceIn(8, 60)
                val history = creationRepository.recentMessages(project.id, windowLimit)
                    .filter { it.role == "user" || it.role == "assistant" }
                    .map { ChatMessage(it.role, it.content) }

                creationRepository.saveMessage(
                    CreationMessageEntity(
                        id = UUID.randomUUID().toString(),
                        projectId = project.id,
                        role = "user",
                        content = userDisplayContent
                    )
                )

                val refs = creationRepository.getEnabledReferences(project.id)
                val messages = buildMessages(project, refs, history)
                val (rawReply, modelLabel) = streamModelReply(
                    active = active,
                    messages = messages,
                    minMaxTokens = 3584,
                    onDelta = { partial ->
                        _discussionStreamingText.value = CreationCodec.stripStreamingTags(partial)
                    }
                )

                val parsed = CreationCodec.parse(rawReply)
                val hasStructuredData = parsed.proposals.isNotEmpty() ||
                    !parsed.proposedMasterOutline.isNullOrBlank() ||
                    !parsed.proposedUpcomingPlan.isNullOrBlank()
                val displayText = parsed.displayContent.ifBlank {
                    if (hasStructuredData) "已整理好结构化创作方案，请点击下方卡片查看或采纳。" else ""
                }

                if (displayText.isNotBlank()) {
                    creationRepository.saveMessage(
                        CreationMessageEntity(
                            id = UUID.randomUUID().toString(),
                            projectId = project.id,
                            role = "assistant",
                            content = displayText,
                            quickOptionsJson = creationRepository.encodeQuickOptions(parsed.directions),
                            proposalsJson = creationRepository.encodeProposals(parsed.proposals),
                            proposedTitle = parsed.proposedTitle,
                            proposedMasterOutline = parsed.proposedMasterOutline,
                            proposedUpcomingPlan = parsed.proposedUpcomingPlan,
                            modelUsed = modelLabel
                        )
                    )
                    if (autoApplyReturnedOutline &&
                        (!parsed.proposedTitle.isNullOrBlank() ||
                            !parsed.proposedMasterOutline.isNullOrBlank() ||
                            !parsed.proposedUpcomingPlan.isNullOrBlank())
                    ) {
                        val latest = creationRepository.getProject(project.id) ?: project
                        val firstBeatTitle = OutlineBeatCodec.parseBeats(parsed.proposedUpcomingPlan.orEmpty())
                            .firstOrNull()?.chapterTitle
                        val resolvedTitle = parsed.proposedTitle ?: latest.title
                        creationRepository.updateProject(
                            latest.copy(
                                title = resolvedTitle,
                                masterOutline = parsed.proposedMasterOutline ?: latest.masterOutline,
                                upcomingPlan = parsed.proposedUpcomingPlan ?: latest.upcomingPlan,
                                firstChapterTitle = latest.firstChapterTitle.ifBlank { firstBeatTitle.orEmpty() }
                            )
                        )
                        if (resolvedTitle.isNotBlank() && resolvedTitle != latest.title && !latest.linkedBookId.isNullOrBlank()) {
                            bookRepository.updateBookTitle(latest.linkedBookId, resolvedTitle)
                        }
                        _statusMessage.value = "已自动将定稿大纲写入当前创作项目"
                    } else if (!parsed.proposedTitle.isNullOrBlank()) {
                        val latest = creationRepository.getProject(project.id) ?: project
                        if (CreationRepository.isDefaultProjectTitle(latest.title)) {
                            creationRepository.updateTitle(latest.id, parsed.proposedTitle)
                        }
                    }
                    // 当总消息数明显超出短期直传窗口时，后台静默刷新早期共识记忆防遗忘
                    val totalAfterSave = creationRepository.getAllMessages(project.id).size
                    if (totalAfterSave >= windowLimit + 4 && !_compressingMemory.value) {
                        compressEarlierHistoryNow(silent = true)
                    }
                } else if (_error.value == null) {
                    _error.value = "AI 未返回有效内容，请重试"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                _error.value = "创作请求失败：${t.message ?: t.javaClass.simpleName}"
            } finally {
                _discussionGenerating.value = false
                _discussionStreamingText.value = ""
            }
        }
    }

    private suspend fun streamModelReply(
        active: Pair<com.novelai.assistant.data.repository.ApiProviderConfig, String>,
        messages: List<ChatMessage>,
        minMaxTokens: Int,
        onDelta: (String) -> Unit
    ): Pair<String, String> {
        val (provider, model) = active
        val effectiveModel = model.ifBlank { provider.selectedModel }
        val effectiveProvider = provider.copy(selectedModel = effectiveModel)
        val modelLabel = "${provider.providerName} · ${effectiveModel.ifBlank { "未命名模型" }}"
        val builder = StringBuilder()
        var promptTokens = 0L
        var completionTokens = 0L

        aiClientFactory.clientFor(effectiveProvider.kind)
            .streamChat(
                effectiveProvider,
                messages,
                maxOf(effectiveProvider.maxTokens, minMaxTokens),
                effectiveProvider.temperature
            )
            .collect { event ->
                when (event) {
                    is StreamEvent.Delta -> {
                        builder.append(event.text)
                        onDelta(builder.toString())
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
        return builder.toString() to modelLabel
    }

    private suspend fun ensureActiveProject(
        defaultMode: CreationMode = CreationMode.CO_CREATE
    ): CreationProjectEntity {
        val curId = _selectedProjectId.value
        if (curId.isNotBlank()) {
            creationRepository.getProject(curId)?.let { return it }
        }
        val created = creationRepository.createProject(mode = defaultMode)
        _selectedProjectId.value = created.id
        return created
    }

    private fun resolveChatProvider(
        primary: TaskScene,
        secondary: TaskScene,
        tertiary: TaskScene
    ) = aiConfigRepository.resolveActive(primary)
        ?: aiConfigRepository.resolveActive(secondary)
        ?: aiConfigRepository.resolveActive(tertiary)

    private fun formatModelLabel(
        primary: TaskScene,
        secondary: TaskScene,
        tertiary: TaskScene
    ): String = resolveChatProvider(primary, secondary, tertiary)?.let { (provider, model) ->
        val modelName = model.ifBlank { provider.selectedModel }.ifBlank { "未选择模型" }
        "${provider.providerName} · $modelName"
    } ?: "未配置模型"
}
