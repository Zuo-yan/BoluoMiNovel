package com.novelai.assistant.ui.reader

import com.novelai.assistant.data.db.ChapterEntity

internal fun resolveResumeChapterIndex(
    chapters: List<ChapterEntity>,
    requestedIndex: Int,
    savedChapterId: String?,
    savedIndex: Int,
    databaseIndex: Int,
    hasAnchor: (String) -> Boolean
): Int {
    if (chapters.isEmpty()) return -1
    if (requestedIndex >= 0) return requestedIndex.coerceAtMost(chapters.lastIndex)

    if (savedChapterId != null) {
        val chapterIndex = chapters.indexOfFirst { it.id == savedChapterId }
        if (chapterIndex >= 0) return chapterIndex
    } else {
        val legacyChapter = chapters.getOrNull(savedIndex)
        val databaseChapter = chapters.getOrNull(databaseIndex)
        // Old preferences only saved an index. A newly inserted chapter can occupy
        // that index, while Room has already moved progress to the anchored chapter.
        if (legacyChapter != null &&
            (databaseChapter == null || hasAnchor(legacyChapter.id) || !hasAnchor(databaseChapter.id))
        ) {
            return savedIndex
        }
    }

    return (databaseIndex.takeIf { it >= 0 } ?: savedIndex).coerceIn(0, chapters.lastIndex)
}
