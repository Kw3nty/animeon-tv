package cc.animeon.tv.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException

/**
 * Re-throws coroutine cancellation (leaving a screen, a newer request replacing an older one) so it is not
 * reported as a network error. Timeouts are real failures and stay catchable.
 */
fun rethrowCancel(e: Throwable) {
    if (e is CancellationException && e !is TimeoutCancellationException) throw e
}

/** [runCatching] that keeps coroutine cancellation intact. */
inline fun <T> attempt(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: Throwable) {
    rethrowCancel(e)
    Result.failure(e)
}
