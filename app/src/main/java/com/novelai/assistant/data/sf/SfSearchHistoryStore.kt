package com.novelai.assistant.data.sf

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/** 纯 Kotlin 菠萝包搜索历史编解码与去重/截断规则，便于纯 JVM 单测。 */
object SfSearchHistoryCodec {
    const val MAX_HISTORY_ITEMS = 12
    const val MAX_QUERY_LENGTH = 60

    private val json = Json { ignoreUnknownKeys = true }

    /** 搜索请求本身不强行套用 60 字历史截断，仅折叠首尾与多余空白。 */
    fun normalizeQueryForSearch(query: String): String =
        query.trim().replace(Regex("\\s+"), " ")

    /** 写入历史时按 Unicode 码点安全截断，避免切碎 emoji 代理对。 */
    fun normalize(query: String, maxCodePoints: Int = MAX_QUERY_LENGTH): String {
        val collapsed = normalizeQueryForSearch(query)
        if (collapsed.isEmpty() || maxCodePoints <= 0) return ""
        val count = collapsed.codePointCount(0, collapsed.length)
        if (count <= maxCodePoints) return collapsed
        val endIdx = collapsed.offsetByCodePoints(0, maxCodePoints)
        return collapsed.substring(0, endIdx).trimEnd()
    }

    fun record(
        existing: List<String>,
        rawQuery: String,
        limit: Int = MAX_HISTORY_ITEMS
    ): List<String> {
        val cleaned = normalize(rawQuery)
        if (cleaned.isEmpty() || limit <= 0) return existing.take(limit.coerceAtLeast(0))
        return (listOf(cleaned) + existing.filterNot { it.equals(cleaned, ignoreCase = true) })
            .take(limit)
    }

    fun remove(existing: List<String>, query: String): List<String> {
        val target = normalize(query)
        if (target.isEmpty()) return existing
        return existing.filterNot { it.equals(target, ignoreCase = true) }
    }

    fun filterSuggestions(history: List<String>, input: String, limit: Int = 6): List<String> {
        val needle = normalizeQueryForSearch(input)
        if (needle.isEmpty()) return history.take(limit)
        return history
            .filter { it.contains(needle, ignoreCase = true) && !it.equals(needle, ignoreCase = true) }
            .take(limit)
    }

    fun encode(items: List<String>): String =
        json.encodeToString(ListSerializer(String.serializer()), items)

    fun decode(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            json.decodeFromString(ListSerializer(String.serializer()), raw)
                .map(::normalize)
                .filter { it.isNotEmpty() }
                .distinctBy { it.lowercase() }
                .take(MAX_HISTORY_ITEMS)
        }.getOrDefault(emptyList())
    }
}

/** 基于 Jetpack DataStore 持久化的菠萝包搜索历史仓储。 */
@Singleton
class SfSearchHistoryStore @Inject constructor(
    private val dataStore: DataStore<Preferences>
) {
    private val historyKey = stringPreferencesKey("sf_search_history_v1")

    val history: Flow<List<String>> = dataStore.data.map { prefs ->
        SfSearchHistoryCodec.decode(prefs[historyKey])
    }

    suspend fun record(query: String) {
        val cleaned = SfSearchHistoryCodec.normalize(query)
        if (cleaned.isEmpty()) return
        dataStore.edit { prefs ->
            val current = SfSearchHistoryCodec.decode(prefs[historyKey])
            prefs[historyKey] = SfSearchHistoryCodec.encode(
                SfSearchHistoryCodec.record(current, cleaned)
            )
        }
    }

    suspend fun remove(query: String) {
        dataStore.edit { prefs ->
            val current = SfSearchHistoryCodec.decode(prefs[historyKey])
            prefs[historyKey] = SfSearchHistoryCodec.encode(
                SfSearchHistoryCodec.remove(current, query)
            )
        }
    }

    suspend fun clear() {
        dataStore.edit { prefs ->
            prefs.remove(historyKey)
        }
    }
}
