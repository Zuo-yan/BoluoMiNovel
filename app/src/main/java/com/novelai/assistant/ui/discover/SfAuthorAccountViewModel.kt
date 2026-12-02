package com.novelai.assistant.ui.discover

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.novelai.assistant.data.sf.SfAuthorDynamic
import com.novelai.assistant.data.sf.SfException
import com.novelai.assistant.data.sf.SfSessionRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class SfAuthorSocialState(
    val bookId: String = "",
    val authorAccountId: String? = null,
    val accountIdMissing: Boolean = false,
    val missingReason: String? = null,
    val isFollowed: Boolean? = null,
    val followBusy: Boolean = false,
    val followMessage: String? = null,
    val dynamics: List<SfAuthorDynamic> = emptyList(),
    val dynamicsLoading: Boolean = false,
    val dynamicsLoadingMore: Boolean = false,
    val dynamicsHasMore: Boolean = false,
    val dynamicsError: String? = null
)

@HiltViewModel
class SfAuthorAccountViewModel @Inject constructor(
    private val session: SfSessionRepository
) : ViewModel() {
    val account = session.account
    val safety = session.safety

    private val _state = MutableStateFlow(SfAuthorSocialState())
    val state = _state.asStateFlow()

    private var loadJob: Job? = null
    private var followJob: Job? = null
    private var dynamicsPage = 0
    private var loadGeneration = 0

    fun loadForBook(bookId: String, portfolioAccountId: String? = null) {
        val normalizedBookId = bookId.removePrefix("sf:")
        if (!normalizedBookId.matches(Regex("\\d+"))) {
            _state.value = SfAuthorSocialState(
                bookId = bookId,
                accountIdMissing = true,
                missingReason = "此作品没有有效的菠萝包书号，无法获取作者账号 ID 与动态"
            )
            return
        }
        val gen = ++loadGeneration
        loadJob?.cancel()
        dynamicsPage = 0
        _state.value = SfAuthorSocialState(bookId = normalizedBookId, dynamicsLoading = true)
        loadJob = viewModelScope.launch {
            try {
                val detail = try {
                    session.novelDetail(normalizedBookId)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                val resolvedId = detail?.authorId?.takeIf { it.matches(Regex("\\d+")) }
                    ?: portfolioAccountId?.takeIf { it.matches(Regex("\\d+")) }
                if (gen != loadGeneration) return@launch
                if (resolvedId == null) {
                    _state.value = SfAuthorSocialState(
                        bookId = normalizedBookId,
                        accountIdMissing = true,
                        missingReason = "官方接口未返回该作者的账号 ID，暂无法查看作者动态或执行关注"
                    )
                    return@launch
                }
                _state.update { it.copy(authorAccountId = resolvedId, accountIdMissing = false, missingReason = null) }
                val followState = if (session.hasSession) {
                    try {
                        session.authorFollowState(resolvedId)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                } else {
                    null
                }
                if (gen != loadGeneration) return@launch
                _state.update { it.copy(isFollowed = followState) }

                val rawPage1 = session.authorDynamics(resolvedId, page = 1, size = PAGE_SIZE)
                val page1 = rawPage1.distinctBy { it.id }
                if (gen != loadGeneration) return@launch
                dynamicsPage = 1
                _state.update {
                    it.copy(
                        dynamics = page1,
                        dynamicsLoading = false,
                        dynamicsHasMore = rawPage1.size >= PAGE_SIZE,
                        dynamicsError = null
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gen == loadGeneration) {
                    _state.update {
                        it.copy(
                            dynamicsLoading = false,
                            dynamicsError = e.message ?: "作者动态加载失败"
                        )
                    }
                }
            }
        }
    }

    fun loadMoreDynamics() {
        val current = _state.value
        val aid = current.authorAccountId ?: return
        if (current.dynamicsLoading || current.dynamicsLoadingMore || !current.dynamicsHasMore) return
        val nextPage = dynamicsPage + 1
        val gen = loadGeneration
        viewModelScope.launch {
            _state.update { it.copy(dynamicsLoadingMore = true, dynamicsError = null) }
            try {
                val list = session.authorDynamics(aid, page = nextPage, size = PAGE_SIZE)
                if (gen != loadGeneration) return@launch
                val merged = (current.dynamics + list).distinctBy { it.id }
                dynamicsPage = nextPage
                _state.update {
                    it.copy(
                        dynamics = merged,
                        dynamicsLoadingMore = false,
                        dynamicsHasMore = list.size >= PAGE_SIZE && merged.size > current.dynamics.size
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gen == loadGeneration) {
                    _state.update {
                        it.copy(
                            dynamicsLoadingMore = false,
                            dynamicsError = e.message ?: "更多动态加载失败"
                        )
                    }
                }
            }
        }
    }

    fun toggleFollow() {
        val current = _state.value
        if (current.followBusy) return
        val aid = current.authorAccountId
        if (aid.isNullOrBlank()) {
            _state.update { it.copy(followMessage = current.missingReason ?: "缺少作者账号 ID，无法关注") }
            return
        }
        if (!session.hasSession) {
            _state.update { it.copy(followMessage = "请先在「菠萝包」主页登录账号后再关注作者") }
            return
        }
        if (safety.value.blocked) {
            _state.update { it.copy(followMessage = safety.value.message.ifBlank { "当前请求保护生效中，已暂停写操作" }) }
            return
        }
        val targetFollow = !(current.isFollowed == true)
        followJob?.cancel()
        followJob = viewModelScope.launch {
            _state.update { it.copy(followBusy = true, followMessage = null) }
            try {
                val res = session.setAuthorFollow(aid, targetFollow)
                _state.update {
                    it.copy(
                        followBusy = false,
                        isFollowed = res.followed,
                        followMessage = res.message
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SfException) {
                _state.update {
                    it.copy(
                        followBusy = false,
                        followMessage = e.message ?: "关注操作失败"
                    )
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        followBusy = false,
                        followMessage = e.message ?: "关注操作失败"
                    )
                }
            }
        }
    }

    fun clearFollowMessage() {
        _state.update { it.copy(followMessage = null) }
    }

    private companion object {
        const val PAGE_SIZE = 20
    }
}
