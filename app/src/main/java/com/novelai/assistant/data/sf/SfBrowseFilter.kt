package com.novelai.assistant.data.sf

/** 菠萝包连载/完结状态筛选，对应官方 novels/{cat}/sysTags/novels 的 isfinish 参数。 */
enum class SfFinishFilter(val label: String, val queryValue: String?) {
    ALL("全部状态", null),
    SERIALIZING("连载中", "not"),
    FINISHED("已完结", "is")
}

/** 菠萝包字数区间筛选，对应官方 charcountbegin / charcountend 参数。 */
enum class SfWordCountFilter(val label: String, val begin: Int?, val end: Int?) {
    ALL("全部字数", null, null),
    UNDER_30W("30万以下", 0, 300_000),
    W30_TO_50("30-50万", 300_000, 500_000),
    W50_TO_100("50-100万", 500_000, 1_000_000),
    OVER_100W("100万以上", 1_000_000, 0)
}

/** Category, work tags, finish status and word count are independent constraints kept together across refresh and paging. */
data class SfBrowseFilter(
    val categoryId: Int = 0,
    val tagIds: Set<Int> = emptySet(),
    val finishFilter: SfFinishFilter = SfFinishFilter.ALL,
    val wordCountFilter: SfWordCountFilter = SfWordCountFilter.ALL
) {
    val active: Boolean
        get() = categoryId != 0 ||
            tagIds.isNotEmpty() ||
            finishFilter != SfFinishFilter.ALL ||
            wordCountFilter != SfWordCountFilter.ALL

    val activeSheetFilterCount: Int
        get() = tagIds.size +
            (if (finishFilter != SfFinishFilter.ALL) 1 else 0) +
            (if (wordCountFilter != SfWordCountFilter.ALL) 1 else 0)
}

data class SfCategory(val id: Int, val name: String)
