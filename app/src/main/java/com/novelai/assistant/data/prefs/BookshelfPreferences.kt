package com.novelai.assistant.data.prefs

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

enum class SortDirection(val label: String) {
    DESC("倒序"),
    ASC("正序");

    fun toggled(): SortDirection = if (this == DESC) ASC else DESC
}

enum class BookshelfSort(val label: String, val defaultDirection: SortDirection) {
    RECENTLY_READ("最近阅读", SortDirection.DESC),
    DATE_ADDED("加入时间", SortDirection.DESC),
    TITLE("书名", SortDirection.ASC),
    AUTHOR("作者", SortDirection.ASC),
    PROGRESS("阅读进度", SortDirection.DESC),
    CHAPTER_COUNT("章节数", SortDirection.DESC)
}

data class BookshelfSortState(
    val sort: BookshelfSort = BookshelfSort.RECENTLY_READ,
    val direction: SortDirection = sort.defaultDirection
)

@Singleton
class BookshelfPreferences @Inject constructor(private val dataStore: DataStore<Preferences>) {
    private val localSortKey = stringPreferencesKey("local_bookshelf_sort")
    private val localDirectionKey = stringPreferencesKey("local_bookshelf_sort_direction")
    private val cloudSortKey = stringPreferencesKey("cloud_bookshelf_sort")
    private val cloudDirectionKey = stringPreferencesKey("cloud_bookshelf_sort_direction")

    val localSort: Flow<BookshelfSort> = observeSort(localSortKey)
    val cloudSort: Flow<BookshelfSort> = observeSort(cloudSortKey)

    val localSortState: Flow<BookshelfSortState> = observeSortState(localSortKey, localDirectionKey)
    val cloudSortState: Flow<BookshelfSortState> = observeSortState(cloudSortKey, cloudDirectionKey)

    suspend fun setLocalSort(sort: BookshelfSort) {
        dataStore.edit { prefs ->
            val prevSort = parseSort(prefs[localSortKey])
            prefs[localSortKey] = sort.name
            if (prevSort != sort || prefs[localDirectionKey] == null) {
                prefs[localDirectionKey] = sort.defaultDirection.name
            }
        }
    }

    suspend fun setLocalSort(sort: BookshelfSort, direction: SortDirection) {
        dataStore.edit { prefs ->
            prefs[localSortKey] = sort.name
            prefs[localDirectionKey] = direction.name
        }
    }

    suspend fun toggleLocalSortDirection() {
        val current = localSortState.first()
        dataStore.edit { prefs ->
            prefs[localSortKey] = current.sort.name
            prefs[localDirectionKey] = current.direction.toggled().name
        }
    }

    suspend fun setCloudSort(sort: BookshelfSort) {
        dataStore.edit { prefs ->
            val prevSort = parseSort(prefs[cloudSortKey])
            prefs[cloudSortKey] = sort.name
            if (prevSort != sort || prefs[cloudDirectionKey] == null) {
                prefs[cloudDirectionKey] = sort.defaultDirection.name
            }
        }
    }

    suspend fun setCloudSort(sort: BookshelfSort, direction: SortDirection) {
        dataStore.edit { prefs ->
            prefs[cloudSortKey] = sort.name
            prefs[cloudDirectionKey] = direction.name
        }
    }

    suspend fun toggleCloudSortDirection() {
        val current = cloudSortState.first()
        dataStore.edit { prefs ->
            prefs[cloudSortKey] = current.sort.name
            prefs[cloudDirectionKey] = current.direction.toggled().name
        }
    }

    private fun parseSort(raw: String?): BookshelfSort =
        BookshelfSort.entries.firstOrNull { it.name == raw } ?: BookshelfSort.RECENTLY_READ

    private fun parseDirection(raw: String?, fallback: SortDirection): SortDirection =
        SortDirection.entries.firstOrNull { it.name == raw } ?: fallback

    private fun observeSort(key: Preferences.Key<String>): Flow<BookshelfSort> =
        dataStore.data.map { preferences -> parseSort(preferences[key]) }

    private fun observeSortState(
        sortKey: Preferences.Key<String>,
        dirKey: Preferences.Key<String>
    ): Flow<BookshelfSortState> = dataStore.data.map { preferences ->
        val sort = parseSort(preferences[sortKey])
        val dir = parseDirection(preferences[dirKey], sort.defaultDirection)
        BookshelfSortState(sort = sort, direction = dir)
    }
}
