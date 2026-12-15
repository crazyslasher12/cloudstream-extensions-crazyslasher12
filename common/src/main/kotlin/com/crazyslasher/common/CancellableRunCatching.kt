package com.crazyslasher.common

import kotlinx.coroutines.CancellationException

/**
 * Safe wrapper for suspending provider requests.
 * Ordinary network failures become Result.failure, but coroutine cancellation
 * is always propagated so timeouts and user navigation can stop work promptly.
 */
suspend fun <T> cancellableRunCatching(block: suspend () -> T): Result<T> {
    return try {
        Result.success(block())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(error)
    }
}
