package com.novelai.assistant.data.sf

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

@Serializable
data class SfSafetyState(
    val kind: SfFailureKind? = null,
    val message: String = "",
    val until: Long = 0,
    val nextRequestAt: Long = 0,
    val nextWriteAt: Long = 0
) {
    val blocked get() = (kind == SfFailureKind.RISK || kind == SfFailureKind.RATE_LIMIT) && until > System.currentTimeMillis()
    val requiresLogin get() = kind == SfFailureKind.AUTH || kind == SfFailureKind.RISK
    fun writeCooldownRemaining(nowMs: Long = System.currentTimeMillis()): Long =
        (nextWriteAt - nowMs).coerceAtLeast(0L)
}

/** 温和的请求平滑队列流控，不盲目自锁，仅在官方明确返回 1148 验证码或写接口限流时熔断提示 */
class SfRequestGuard(
    initial: SfSafetyState = SfSafetyState(),
    private val persist: (SfSafetyState) -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
    private val wait: suspend (Long) -> Unit = { delay(it) },
    private val applicationScope: CoroutineScope? = null
) {
    private val lock = Mutex()
    private val epoch = java.util.concurrent.atomic.AtomicLong()
    private val mutable = MutableStateFlow(initial)
    private var expiryJob: Job? = null
    val state = mutable.asStateFlow()
    init { scheduleExpiry(initial.until) }
    fun invalidatePending() { epoch.incrementAndGet() }
    fun writeCooldownRemainingMillis(): Long = mutable.value.writeCooldownRemaining(now())
    private fun save(value: SfSafetyState) {
        val previousExpiry = mutable.value.until
        persist(value)
        mutable.value = value
        if (previousExpiry != value.until) scheduleExpiry(value.until)
    }

    private fun scheduleExpiry(until: Long) {
        expiryJob?.cancel()
        if (until <= 0) return
        expiryJob = applicationScope?.launch {
            delay((until - now()).coerceAtLeast(0L))
            lock.withLock {
                val current = mutable.value
                if (current.until == until && now() >= until) {
                    expiryJob = null
                    save(current.copy(kind = null, message = "", until = 0L))
                }
            }
        }
    }

    suspend fun acknowledgeCooldown() = lock.withLock {
        save(SfSafetyState())
    }

    suspend fun forceBypass() = lock.withLock {
        save(SfSafetyState())
    }

    suspend fun loginSucceeded() = lock.withLock {
        save(SfSafetyState())
    }

    suspend fun <T> request(path: String, recovery: Boolean = false, block: suspend () -> T): T {
        val requestedEpoch = epoch.get()
        return lock.withLock {
            if (requestedEpoch != epoch.get()) throw CancellationException("Session changed")
            val s = mutable.value
            // 仅在官方明确风控或限流熔断中且未被强行解除时拦截
            if ((s.kind == SfFailureKind.RISK || s.kind == SfFailureKind.RATE_LIMIT) && !recovery) {
                if (now() < s.until) {
                    throw SfException(
                        s.kind,
                        s.message.ifBlank {
                            if (s.kind == SfFailureKind.RATE_LIMIT) "请求触发限流保护，请稍后再试"
                            else "官方平台要求安全验证，请在官方 App 完成后继续"
                        },
                        retryAfterMillis = if (s.kind == SfFailureKind.RATE_LIMIT) (s.until - now()).coerceAtLeast(0L) else null
                    )
                } else {
                    save(s.copy(kind = null, message = "", until = 0L))
                }
            }

            // 平滑温和队列排队，避免高频并发，不抛异常阻断用户
            val time = now()
            val chapter = path.startsWith("Chaps/")
            val due = s.nextRequestAt
            if (due > time) {
                wait((due - time).coerceAtMost(3_000L))
            }
            if (requestedEpoch != epoch.get()) throw CancellationException("Session changed")

            val gap = if (chapter) CHAPTER_GAP else REQUEST_GAP
            save(mutable.value.copy(nextRequestAt = now() + gap))

            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: SfException) {
                recordFailureIfBlocking(e, isWrite = false)
                throw e
            }
        }
    }

    private fun recordFailureIfBlocking(e: SfException, isWrite: Boolean) {
        val errNow = now()
        val current = mutable.value
        when (e.kind) {
            SfFailureKind.RISK -> {
                save(
                    mutable.value.copy(
                        kind = SfFailureKind.RISK,
                        message = e.message.orEmpty().ifBlank {
                            if (isWrite) "平台要求安全验证，已熔断写操作" else "平台要求安全验证，已停止请求"
                        },
                        until = maxOf(current.until, errNow + RISK_COOLING)
                    )
                )
            }
            SfFailureKind.RATE_LIMIT -> {
                val cool = (e.retryAfterMillis ?: RATE_LIMIT_COOLING).coerceAtLeast(RATE_LIMIT_MIN_COOLING)
                if (current.kind == SfFailureKind.RISK && current.until > errNow) {
                    save(current.copy(until = maxOf(current.until, errNow + cool)))
                    return
                }
                save(
                    mutable.value.copy(
                        kind = SfFailureKind.RATE_LIMIT,
                        message = e.message.orEmpty().ifBlank {
                            if (isWrite) "请求被限流（429），已暂停后续写操作" else "请求被限流（429），已暂停请求"
                        },
                        until = maxOf(current.until, errNow + cool)
                    )
                )
            }
            else -> Unit
        }
    }

    /**
     * 写操作专用节流与熔断通道：
     * - 写操作间隔至少 [cooldownMs]（默认 2500ms），冷却期内直接抛出 [SfFailureKind.COOLDOWN] 避免连点刷请求；
     * - 遇到 1148 / 403 ([SfFailureKind.RISK]) 或 429 ([SfFailureKind.RATE_LIMIT]) 立即熔断并阻止后续写请求。
     */
    suspend fun <T> requestWrite(
        path: String,
        cooldownMs: Long = WRITE_GAP,
        waitForCooldown: Boolean = false,
        block: suspend () -> T
    ): T {
        val requestedEpoch = epoch.get()
        return lock.withLock {
            if (requestedEpoch != epoch.get()) throw CancellationException("Session changed")
            var s = mutable.value
            val currentNow = now()
            if (s.kind == SfFailureKind.RISK || s.kind == SfFailureKind.RATE_LIMIT) {
                if (currentNow < s.until) {
                    throw SfException(
                        s.kind,
                        s.message.ifBlank {
                            if (s.kind == SfFailureKind.RATE_LIMIT) "写操作触发平台限流（429），已熔断暂停"
                            else "官方平台要求安全验证，已熔断写操作，请在官方 App 完成后继续"
                        },
                        retryAfterMillis = (s.until - currentNow).coerceAtLeast(0L)
                    )
                } else {
                    s = s.copy(kind = null, message = "", until = 0L)
                    save(s)
                }
            }

            val effectiveCooldown = cooldownMs.coerceAtLeast(WRITE_GAP)
            val remainingWrite = s.nextWriteAt - currentNow
            if (remainingWrite > 0L && !waitForCooldown) {
                val seconds = ((remainingWrite + 999L) / 1000L).coerceAtLeast(1L)
                throw SfException(
                    SfFailureKind.COOLDOWN,
                    "操作过于频繁，请 ${seconds} 秒后再试",
                    retryAfterMillis = remainingWrite
                )
            }

            val due = if (waitForCooldown) maxOf(s.nextRequestAt, s.nextWriteAt) else s.nextRequestAt
            if (due > currentNow) {
                wait(due - currentNow)
            }
            if (requestedEpoch != epoch.get()) throw CancellationException("Session changed")

            val afterWaitNow = now()
            save(
                s.copy(
                    nextRequestAt = afterWaitNow + REQUEST_GAP,
                    nextWriteAt = afterWaitNow + effectiveCooldown
                )
            )

            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: SfException) {
                recordFailureIfBlocking(e, isWrite = true)
                throw e
            }
        }
    }

    companion object {
        const val REQUEST_GAP = 300L
        const val CHAPTER_GAP = 600L
        const val WRITE_GAP = 2_500L
        const val RISK_COOLING = 15 * 60_000L
        const val RATE_LIMIT_COOLING = 5 * 60_000L
        const val RATE_LIMIT_MIN_COOLING = 30_000L
    }
}
