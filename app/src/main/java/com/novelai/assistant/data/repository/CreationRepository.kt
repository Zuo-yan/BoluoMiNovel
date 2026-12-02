package com.novelai.assistant.data.repository

import androidx.room.withTransaction
import com.novelai.assistant.data.db.ChapterOriginType
import com.novelai.assistant.data.db.CreationMessageDao
import com.novelai.assistant.data.db.CreationMessageEntity
import com.novelai.assistant.data.db.CreationMode
import com.novelai.assistant.data.db.CreationProjectDao
import com.novelai.assistant.data.db.CreationProjectEntity
import com.novelai.assistant.data.db.CreationReferenceDao
import com.novelai.assistant.data.db.CreationReferenceEntity
import com.novelai.assistant.data.db.NovelDatabase
import com.novelai.assistant.data.db.ReferenceRole
import com.novelai.assistant.data.db.ReferenceSourceType
import com.novelai.assistant.data.importer.ReferenceDocumentParser
import com.novelai.assistant.domain.OutlineBeatCodec
import com.novelai.assistant.domain.StoryProposal
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

enum class BookExcerptScope(val label: String, val hint: String) {
    OPENING_STYLE("前 3 章文风样本", "提取书架书籍前 3 章（每章约 2500 字）用于模仿行文口吻与节奏"),
    OUTLINE_AND_SYNOPSIS("已有大纲与章节梗概", "提取主线总纲/细纲及前 15 章摘要脉络作为结构设定参考")
}

data class PublishedBookTarget(
    val bookId: String,
    val firstChapterId: String,
    val bookTitle: String,
    val isNewlyCreated: Boolean
)

/**
 * 判定创作项目标题是否仍属于空白或默认占位标题。
 */
fun isDefaultProjectTitle(title: String): Boolean {
    val clean = title.trim()
    return clean.isBlank() || clean == "未命名创作项目" || clean == "未命名新书"
}

private val AUTO_TITLE_POLITE_PREFIX_REGEX = Regex(
    """^(?:请问|请|麻烦你|麻烦|帮我|替我|给我|为我|我想|我要|我想要|想让你|让你|试着|尝试|能否|能不能|可以|我倾向(?:于)?这个方向[：:]?|方向[：:]?)\s*"""
)
private val AUTO_TITLE_VERB_PREFIX_REGEX = Regex(
    """^(?:从零)?(?:写|创作|构思|策划|生成|编写|编|设计|开|来|做)\s*(?:一?[本部篇个套段场]|点)?\s*"""
)
private val AUTO_TITLE_TOPIC_PREFIX_REGEX = Regex(
    """^(?:关于|有关|讲述|讲的是|讲|主题[：:]|脑洞[：:]|题材[：:]|设定[：:])\s*"""
)
private val AUTO_TITLE_PUNCT_SPLIT_REGEX = Regex("""[，,。\.！!？?；;\n\r…—~～]+""")

/**
 * 从用户的创作输入中提取干净简短的暂定项目标题：
 * - 剥离常见客套与引导前缀（如“帮我写一个”“我想写一本”“关于”）
 * - 按首个分句标点或前 14 字截断
 * - 全空白或纯标点返回空串
 */
fun deriveAutoProjectTitle(rawInput: String): String {
    val normalized = rawInput.replace(Regex("""\s+"""), " ").trim()
    if (normalized.isBlank()) return ""

    var working = normalized
    repeat(6) {
        val before = working
        working = working
            .replaceFirst(AUTO_TITLE_POLITE_PREFIX_REGEX, "")
            .replaceFirst(AUTO_TITLE_VERB_PREFIX_REGEX, "")
            .replaceFirst(AUTO_TITLE_TOPIC_PREFIX_REGEX, "")
            .trim()
        if (working == before) return@repeat
    }

    working = working.trimStart('：', ':', '、', '，', ',', '。', '！', '!', '？', '?', ' ', '—', '-')
    if (working.isBlank()) {
        working = normalized
    }

    val firstClause = working
        .split(AUTO_TITLE_PUNCT_SPLIT_REGEX, limit = 2)
        .firstOrNull()
        ?.trim()
        .orEmpty()
    var candidate = if (firstClause.isNotBlank()) firstClause else working

    if (candidate.length >= 2) {
        val pairs = listOf('《' to '》', '「' to '」', '"' to '"', '\'' to '\'', '“' to '”')
        for ((open, close) in pairs) {
            if (candidate.startsWith(open) && candidate.endsWith(close)) {
                candidate = candidate.substring(1, candidate.length - 1).trim()
                break
            }
        }
    }

    candidate = candidate
        .trimStart('《', '「', '"', '\'', '“', '‘')
        .trimEnd('》', '」', '"', '\'', '”', '’', '：', ':', '、')
        .trim()

    if (candidate.length > 14) {
        candidate = candidate.take(14)
            .trimEnd('的', '之', '与', '和', '：', ':', '、', ' ')
            .ifBlank { candidate.take(14).trim() }
    }

    if (candidate.isBlank() || candidate.all { !it.isLetterOrDigit() }) {
        return ""
    }
    return candidate
}

/**
 * 从零创作工作台仓储：
 * - 管理创作项目、共创讨论消息、多来源参考资料的本地持久化
 * - 提供与书架书籍、长期大纲（BookOutlineEntity）及续写工作台的无缝建书联动
 */
@Singleton
class CreationRepository @Inject constructor(
    private val database: NovelDatabase,
    private val projectDao: CreationProjectDao,
    private val messageDao: CreationMessageDao,
    private val referenceDao: CreationReferenceDao,
    private val bookRepository: BookRepository,
    private val outlineRepository: OutlineRepository,
    private val json: Json
) {
    fun observeProjects(): Flow<List<CreationProjectEntity>> = projectDao.observeAll()

    fun observeProject(projectId: String): Flow<CreationProjectEntity?> = projectDao.observeById(projectId)

    fun observeMessages(projectId: String): Flow<List<CreationMessageEntity>> =
        messageDao.observeByProject(projectId)

    fun observeReferences(projectId: String): Flow<List<CreationReferenceEntity>> =
        referenceDao.observeByProject(projectId)

    suspend fun getProject(projectId: String): CreationProjectEntity? = projectDao.getById(projectId)

    suspend fun getEnabledReferences(projectId: String): List<CreationReferenceEntity> =
        referenceDao.getEnabledByProject(projectId)

    suspend fun recentMessages(projectId: String, limit: Int = 20): List<CreationMessageEntity> =
        messageDao.getRecent(projectId, limit.coerceIn(8, 60)).reversed()

    suspend fun getAllMessages(projectId: String): List<CreationMessageEntity> =
        messageDao.getAllByProject(projectId)

    suspend fun createProject(
        title: String = "",
        mode: CreationMode = CreationMode.CO_CREATE
    ): CreationProjectEntity {
        val now = System.currentTimeMillis()
        val entity = CreationProjectEntity(
            id = UUID.randomUUID().toString(),
            title = title.trim(),
            mode = mode,
            createdAt = now,
            updatedAt = now
        )
        projectDao.upsert(entity)
        return entity
    }

    suspend fun updateProject(project: CreationProjectEntity) {
        projectDao.upsert(project.copy(updatedAt = System.currentTimeMillis()))
    }

    /**
     * 更新创作项目标题；若项目已入书架关联书籍，同步更新书架书名。
     */
    suspend fun updateTitle(projectId: String, title: String): CreationProjectEntity? {
        val clean = title.trim()
        if (clean.isBlank()) return null
        val existing = projectDao.getById(projectId) ?: return null
        val updated = existing.copy(
            title = clean,
            updatedAt = System.currentTimeMillis()
        )
        projectDao.upsert(updated)
        existing.linkedBookId
            ?.takeIf { it.isNotBlank() }
            ?.let { linkedId -> bookRepository.updateBookTitle(linkedId, clean) }
        return updated
    }

    /** 更新项目的早期讨论长期共识记忆 */
    suspend fun updateConversationSummary(projectId: String, summary: String): CreationProjectEntity? {
        val existing = projectDao.getById(projectId) ?: return null
        val updated = existing.copy(
            conversationSummary = summary.trim(),
            updatedAt = System.currentTimeMillis()
        )
        projectDao.upsert(updated)
        return updated
    }

    /** 更新项目近期直传原话的滑动窗口条数（限制在 8..60 条） */
    suspend fun updateContextWindowMessages(projectId: String, limit: Int): CreationProjectEntity? {
        val existing = projectDao.getById(projectId) ?: return null
        val bounded = limit.coerceIn(8, 60)
        if (existing.contextWindowMessages == bounded) return existing
        val updated = existing.copy(
            contextWindowMessages = bounded,
            updatedAt = System.currentTimeMillis()
        )
        projectDao.upsert(updated)
        return updated
    }

    suspend fun deleteProject(projectId: String) {
        database.withTransaction {
            messageDao.deleteByProject(projectId)
            referenceDao.deleteByProject(projectId)
            projectDao.deleteById(projectId)
        }
    }

    suspend fun saveMessage(message: CreationMessageEntity) {
        messageDao.insert(message)
        projectDao.getById(message.projectId)?.let { project ->
            projectDao.upsert(project.copy(updatedAt = maxOf(project.updatedAt, message.timestamp)))
        }
    }

    suspend fun clearMessages(projectId: String) = messageDao.deleteByProject(projectId)

    suspend fun addReference(
        projectId: String,
        name: String,
        sourceType: ReferenceSourceType,
        role: ReferenceRole,
        content: String,
        sourceBookId: String? = null
    ): CreationReferenceEntity {
        val normalized = content.replace("\r\n", "\n").trim()
            .take(ReferenceDocumentParser.MAX_STORED_CHARS)
        val entity = CreationReferenceEntity(
            id = UUID.randomUUID().toString(),
            projectId = projectId,
            name = name.trim().ifBlank { "未命名参考资料" },
            sourceType = sourceType,
            role = role,
            content = normalized,
            charCount = normalized.length,
            enabled = true,
            sourceBookId = sourceBookId
        )
        referenceDao.insert(entity)
        projectDao.getById(projectId)?.let { project ->
            projectDao.upsert(project.copy(updatedAt = System.currentTimeMillis()))
        }
        return entity
    }

    suspend fun setReferenceEnabled(id: String, enabled: Boolean) =
        referenceDao.updateEnabled(id, enabled)

    suspend fun setReferenceRole(id: String, role: ReferenceRole) =
        referenceDao.updateRole(id, role)

    suspend fun deleteReference(id: String) = referenceDao.deleteById(id)

    fun encodeQuickOptions(options: List<String>): String =
        runCatching { json.encodeToString(ListSerializer(String.serializer()), options.filter { it.isNotBlank() }.take(4)) }
            .getOrDefault("[]")

    fun decodeQuickOptions(rawJson: String): List<String> {
        if (rawJson.isBlank() || rawJson == "[]") return emptyList()
        return runCatching {
            json.decodeFromString(ListSerializer(String.serializer()), rawJson)
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .take(4)
        }.getOrDefault(emptyList())
    }

    fun encodeProposals(proposals: List<StoryProposal>): String =
        runCatching { json.encodeToString(ListSerializer(StoryProposal.serializer()), proposals.take(4)) }
            .getOrDefault("[]")

    fun decodeProposals(rawJson: String): List<StoryProposal> {
        if (rawJson.isBlank() || rawJson == "[]") return emptyList()
        return runCatching {
            json.decodeFromString(ListSerializer(StoryProposal.serializer()), rawJson).take(4)
        }.getOrDefault(emptyList())
    }

    /** 从书架已有书籍提取文风样本或大纲梗概，组装为可挂载的参考资料 */
    suspend fun buildBookExcerptReference(
        bookId: String,
        scope: BookExcerptScope
    ): Result<Pair<String, String>> = runCatching {
        val book = bookRepository.getBook(bookId) ?: error("书籍不存在或已被删除")
        val chapters = bookRepository.getChapters(bookId).filter { it.content.isNotBlank() }
        val outline = outlineRepository.getOutline(bookId)

        val content = when (scope) {
            BookExcerptScope.OPENING_STYLE -> {
                val headChapters = chapters.take(3)
                if (headChapters.isEmpty()) error("《${book.title}》暂无可读正文内容")
                buildString {
                    appendLine("《${book.title}》${if (book.author.isNotBlank()) "（作者：${book.author}）" else ""}文风开篇样本：")
                    headChapters.forEach { ch ->
                        appendLine()
                        appendLine("【${ch.title}】")
                        appendLine(ch.content.trim().take(2600))
                    }
                }.trim()
            }
            BookExcerptScope.OUTLINE_AND_SYNOPSIS -> {
                val hasOutline = outline != null && (outline.masterOutline.isNotBlank() || outline.upcomingPlan.isNotBlank())
                if (!hasOutline && chapters.isEmpty()) error("《${book.title}》暂无大纲或章节内容")
                buildString {
                    appendLine("《${book.title}》结构与大纲参考：")
                    if (outline != null && outline.masterOutline.isNotBlank()) {
                        appendLine("【主线总纲】")
                        appendLine(outline.masterOutline.trim())
                        appendLine()
                    }
                    if (outline != null && outline.upcomingPlan.isNotBlank()) {
                        appendLine("【分章规划】")
                        appendLine(outline.upcomingPlan.trim().take(3000))
                        appendLine()
                    }
                    if (chapters.isNotEmpty()) {
                        appendLine("【前 ${minOf(chapters.size, 15)} 章内容梗概】")
                        chapters.take(15).forEach { ch ->
                            val preview = ch.content.replace(Regex("\\s+"), " ").trim().take(280)
                            appendLine("• 《${ch.title}》：$preview")
                        }
                    }
                }.trim()
            }
        }.take(ReferenceDocumentParser.MAX_STORED_CHARS)

        val refName = "${book.title} · ${scope.label}"
        refName to content
    }

    /**
     * 将从零创作项目一键保存入书架并打通大纲与续写工作台：
     * - 校验第一章正文非空，避免创建 0 章空书
     * - 若已关联书架书籍且仍存在，同步更新书名、第 1 章内容与长期大纲
     * - 若未关联或原书已删，创建 BookSourceType.AI_ORIGINAL 原创书籍 + 第一章，并同步写入 BookOutlineEntity（自动把第 1 步细纲标为已完成）
     */
    suspend fun publishProjectToBookshelf(projectId: String): Result<PublishedBookTarget> = runCatching {
        val project = projectDao.getById(projectId) ?: error("创作项目不存在")
        val draftBody = project.firstChapterDraft.trim()
        if (draftBody.isBlank()) {
            error("请先生成或填写第一章正文，再保存到书架")
        }

        val resolvedBookTitle = project.title.trim().ifBlank {
            project.themePrompt.trim().take(12).ifBlank { "未命名原创作品" }
        }
        val firstBeat = OutlineBeatCodec.parseBeats(project.upcomingPlan).firstOrNull()
        val resolvedChapterTitle = project.firstChapterTitle.trim().ifBlank {
            firstBeat?.chapterTitle?.takeIf { it.isNotBlank() } ?: "第1章 初章"
        }

        val markedUpcoming = if (project.upcomingPlan.isNotBlank()) {
            val beats = OutlineBeatCodec.parseBeats(project.upcomingPlan)
            if (beats.isNotEmpty()) {
                OutlineBeatCodec.markBeatCompleted(
                    upcomingPlan = project.upcomingPlan,
                    beatIndex = 0,
                    completed = true,
                    existingChapterTitles = setOf(resolvedChapterTitle)
                )
            } else {
                project.upcomingPlan
            }
        } else {
            ""
        }

        val existingLinkedBook = project.linkedBookId?.let { bookRepository.getBook(it) }
        if (existingLinkedBook != null) {
            bookRepository.updateBookTitle(existingLinkedBook.id, resolvedBookTitle)
            val chapters = bookRepository.getChapters(existingLinkedBook.id)
            val firstChapter = chapters.firstOrNull()
            val updatedChapter = if (firstChapter != null) {
                val updated = firstChapter.copy(
                    title = resolvedChapterTitle,
                    content = draftBody,
                    originType = ChapterOriginType.AI_CONTINUATION,
                    promptUsed = project.themePrompt.trim().ifBlank { firstChapter.promptUsed }
                )
                bookRepository.updateChapter(updated)
                updated
            } else {
                bookRepository.saveGeneratedChapter(
                    bookId = existingLinkedBook.id,
                    parentChapterId = null,
                    title = resolvedChapterTitle,
                    content = draftBody,
                    promptUsed = project.themePrompt.trim().ifBlank { null },
                    originType = ChapterOriginType.AI_CONTINUATION
                )
            }
            if (project.masterOutline.isNotBlank() || markedUpcoming.isNotBlank()) {
                outlineRepository.saveOutline(
                    bookId = existingLinkedBook.id,
                    masterOutline = project.masterOutline,
                    upcomingPlan = markedUpcoming,
                    useInContinuation = true
                )
            }
            projectDao.upsert(
                project.copy(
                    title = resolvedBookTitle,
                    firstChapterTitle = resolvedChapterTitle,
                    upcomingPlan = markedUpcoming,
                    updatedAt = System.currentTimeMillis()
                )
            )
            PublishedBookTarget(
                bookId = existingLinkedBook.id,
                firstChapterId = updatedChapter.id,
                bookTitle = resolvedBookTitle,
                isNewlyCreated = false
            )
        } else {
            val (book, chapter) = bookRepository.createOriginalBook(
                title = resolvedBookTitle,
                author = "AI 创作工坊",
                firstChapterTitle = resolvedChapterTitle,
                firstChapterContent = draftBody,
                promptUsed = project.themePrompt.trim().ifBlank { null }
            )
            if (project.masterOutline.isNotBlank() || markedUpcoming.isNotBlank()) {
                outlineRepository.saveOutline(
                    bookId = book.id,
                    masterOutline = project.masterOutline,
                    upcomingPlan = markedUpcoming,
                    useInContinuation = true
                )
            }
            projectDao.upsert(
                project.copy(
                    title = resolvedBookTitle,
                    firstChapterTitle = resolvedChapterTitle,
                    upcomingPlan = markedUpcoming,
                    linkedBookId = book.id,
                    updatedAt = System.currentTimeMillis()
                )
            )
            PublishedBookTarget(
                bookId = book.id,
                firstChapterId = chapter.id,
                bookTitle = resolvedBookTitle,
                isNewlyCreated = true
            )
        }
    }

    companion object {
        fun isDefaultProjectTitle(title: String): Boolean =
            com.novelai.assistant.data.repository.isDefaultProjectTitle(title)

        fun deriveAutoProjectTitle(rawInput: String): String =
            com.novelai.assistant.data.repository.deriveAutoProjectTitle(rawInput)
    }
}
