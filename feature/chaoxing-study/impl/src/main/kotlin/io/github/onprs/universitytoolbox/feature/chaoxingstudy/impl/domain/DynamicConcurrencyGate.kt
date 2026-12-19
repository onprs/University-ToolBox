package io.github.onprs.universitytoolbox.feature.chaoxingstudy.impl.domain

import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * 支持运行期热扩缩容的协程并发配额闸门：
 * - 单一实例长期复用，调用 [updateLimit] 可立即生效且不会替换或破坏在途任务的互斥约束；
 * - 扩容时立刻唤醒队列中的等待者，缩容时平滑等待在途任务自然归还；
 * - 通过同步锁原子维护配额计数，并借助 `resume(Unit) { release() }` 防止交接窗口取消引发配额泄漏。
 */
class DynamicConcurrencyGate(initialLimit: Int) {
    private val lock = Any()
    private var limit: Int = initialLimit.coerceAtLeast(1)
    private var active: Int = 0
    private val waiters = ArrayDeque<CancellableContinuation<Unit>>()

    fun updateLimit(newLimit: Int) {
        val toResume = ArrayList<CancellableContinuation<Unit>>()
        synchronized(lock) {
            limit = newLimit.coerceAtLeast(1)
            drainWaitersLocked(toResume)
        }
        for (cont in toResume) {
            cont.resume(Unit) { _, _, _ -> release() }
        }
    }

    suspend fun <T> withPermit(block: suspend () -> T): T {
        acquire()
        return try {
            block()
        } finally {
            release()
        }
    }

    private suspend fun acquire() {
        val grantedImmediately = synchronized(lock) {
            if (active < limit) {
                active++
                true
            } else {
                false
            }
        }
        if (grantedImmediately) return

        suspendCancellableCoroutine { cont ->
            var resumeNow = false
            synchronized(lock) {
                if (active < limit) {
                    active++
                    resumeNow = true
                } else {
                    waiters.addLast(cont)
                }
            }
            if (resumeNow) {
                cont.resume(Unit) { _, _, _ -> release() }
            } else {
                cont.invokeOnCancellation {
                    synchronized(lock) {
                        waiters.remove(cont)
                    }
                }
            }
        }
    }

    private fun release() {
        val toResume = ArrayList<CancellableContinuation<Unit>>()
        synchronized(lock) {
            if (active > 0) active--
            drainWaitersLocked(toResume)
        }
        for (cont in toResume) {
            cont.resume(Unit) { _, _, _ -> release() }
        }
    }

    private fun drainWaitersLocked(out: MutableList<CancellableContinuation<Unit>>) {
        while (active < limit && waiters.isNotEmpty()) {
            val next = waiters.removeFirst()
            if (next.isActive) {
                active++
                out.add(next)
            }
        }
    }
}
