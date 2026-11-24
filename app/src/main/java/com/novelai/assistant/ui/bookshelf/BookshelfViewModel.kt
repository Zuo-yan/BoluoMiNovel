package com.novelai.assistant.ui.bookshelf

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.novelai.assistant.data.db.BookEntity
import com.novelai.assistant.data.importer.BookImportManager
import com.novelai.assistant.data.prefs.BookshelfPreferences
import com.novelai.assistant.data.prefs.BookshelfSort
import com.novelai.assistant.data.prefs.BookshelfSortState
import com.novelai.assistant.data.prefs.SortDirection
import com.novelai.assistant.data.repository.BookRepository
import com.novelai.assistant.data.repository.CategoryRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.text.Collator
import java.util.Locale
import javax.inject.Inject

enum class ShelfViewMode { GRID, LIST }

internal fun sortLocalBooks(
    books: List<BookEntity>,
    sort: BookshelfSort,
    direction: SortDirection = sort.defaultDirection
): List<BookEntity> {
    if (books.size <= 1) return books
    val collator = Collator.getInstance(Locale.CHINA)
    val asc = direction == SortDirection.ASC
    return when (sort) {
        BookshelfSort.RECENTLY_READ -> {
            val read = books.filter { it.lastReadAt > 0L }
            val unread = books.filter { it.lastReadAt <= 0L }
            val sortedRead = if (asc) {
                read.sortedWith(compareBy<BookEntity> { it.lastReadAt }.thenBy { it.createdAt })
            } else {
                read.sortedWith(compareByDescending<BookEntity> { it.lastReadAt }.thenByDescending { it.createdAt })
            }
            sortedRead + unread
        }
        BookshelfSort.DATE_ADDED -> {
            if (asc) {
                books.sortedBy { it.bookshelfAddedAt ?: it.createdAt }
            } else {
                books.sortedByDescending { it.bookshelfAddedAt ?: it.createdAt }
            }
        }
        BookshelfSort.TITLE -> {
            books.sortedWith { a, b ->
                val cmp = collator.compare(a.title, b.title)
                if (asc) cmp else -cmp
            }
        }
        BookshelfSort.AUTHOR -> {
            val withAuthor = books.filter { it.author.isNotBlank() }
            val noAuthor = books.filter { it.author.isBlank() }
            val sorted = withAuthor.sortedWith { a, b ->
                val cmp = collator.compare(a.author, b.author)
                val finalCmp = if (cmp != 0) cmp else collator.compare(a.title, b.title)
                if (asc) finalCmp else -finalCmp
            }
            sorted + noAuthor
        }
        BookshelfSort.PROGRESS -> {
            if (asc) {
                books.sortedWith(compareBy<BookEntity> { it.readingProgressPercent }.thenBy { it.title })
            } else {
                books.sortedWith(compareByDescending<BookEntity> { it.readingProgressPercent }.thenBy { it.title })
            }
        }
        BookshelfSort.CHAPTER_COUNT -> {
            if (asc) {
                books.sortedWith(compareBy<BookEntity> { it.totalChapters }.thenBy { it.title })
            } else {
                books.sortedWith(compareByDescending<BookEntity> { it.totalChapters }.thenBy { it.title })
            }
        }
    }
}

@HiltViewModel
class BookshelfViewModel @Inject constructor(
    private val bookRepository: BookRepository,
    private val categoryRepository: CategoryRepository,
    private val preferences: BookshelfPreferences
) : ViewModel() {

    private val selectedCategory = MutableStateFlow("全部")
    private val viewModeInternal = MutableStateFlow(ShelfViewMode.GRID)
    val viewMode: StateFlow<ShelfViewMode> = viewModeInternal.asStateFlow()

    private val allBooks = bookRepository.observeBooks()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val categories: StateFlow<List<String>> = categoryRepository.observeCategories()
        .map { cats -> listOf("全部") + cats.map { it.name } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), listOf("全部"))

    val currentCategory: StateFlow<String> = selectedCategory.asStateFlow()
    val sortState: StateFlow<BookshelfSortState> = preferences.localSortState
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), BookshelfSortState())

    val books: StateFlow<List<BookEntity>> =
        combine(allBooks, selectedCategory, sortState) { list, cat, order ->
            val categoryBooks = if (cat == "全部") list else list.filter { it.category == cat }
            sortLocalBooks(categoryBooks, order.sort, order.direction)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _importMessage = MutableStateFlow<String?>(null)
    val importMessage: StateFlow<String?> = _importMessage.asStateFlow()

    private val _importing = MutableStateFlow(false)
    val importing: StateFlow<Boolean> = _importing.asStateFlow()

    fun setViewMode(mode: ShelfViewMode) { viewModeInternal.value = mode }

    fun setSort(sort: BookshelfSort) {
        viewModelScope.launch { preferences.setLocalSort(sort) }
    }

    fun toggleSortDirection() {
        viewModelScope.launch { preferences.toggleLocalSortDirection() }
    }

    fun selectCategory(name: String) { selectedCategory.value = name }

    fun importBook(uri: Uri?) {
        if (uri == null) return
        viewModelScope.launch {
            _importing.value = true
            when (val result = bookRepository.import(uri)) {
                is BookImportManager.ImportResult.Success ->
                    _importMessage.value = "《${result.title}》导入成功，共 ${result.chapterCount} 章"
                is BookImportManager.ImportResult.Failure ->
                    _importMessage.value = result.message
            }
            _importing.value = false
        }
    }

    fun consumeMessage() { _importMessage.value = null }

    fun deleteBook(book: BookEntity) {
        viewModelScope.launch { bookRepository.deleteBook(book.id) }
    }

    fun moveBookToCategory(book: BookEntity, category: String) {
        viewModelScope.launch { bookRepository.updateCategory(book.id, category) }
    }

    fun addCategory(name: String) {
        if (name.isBlank()) return
        viewModelScope.launch { categoryRepository.addCategory(name) }
    }

    fun deleteCategory(name: String) {
        if (name == "全部" || name.isBlank()) return
        viewModelScope.launch {
            categoryRepository.deleteCategoryByName(name)
            bookRepository.resetCategoryBooks(name)
            if (selectedCategory.value == name) {
                selectedCategory.value = "全部"
            }
        }
    }

    fun setBookCover(bookId: String, uri: Uri) {
        viewModelScope.launch {
            val ok = bookRepository.setManualCover(bookId, uri)
            _importMessage.value = if (ok) "封面设置成功" else "封面设置失败，请重试"
        }
    }

    fun clearBookCover(bookId: String) {
        viewModelScope.launch {
            bookRepository.clearManualCover(bookId)
            _importMessage.value = "已恢复默认封面"
        }
    }
}
