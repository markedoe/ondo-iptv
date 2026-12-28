package com.markedoe.ondo

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Ends [scopes] and waits until everything they started is over, before a test takes `Dispatchers.Main` away
 * (`Dispatchers.resetMain()`). A cancelled coroutine still ends on its own dispatcher: work under way on another thread
 * (Home being worked out, a file read) comes back to the main one to end, and after `resetMain()` that reports
 * "Dispatchers.Main was accessed when the platform dispatcher was absent" as an uncaught exception, which fails the
 * next `runTest` of the JVM, in another class.
 *
 * Fails when something of a scope still runs [limitMs] after it was cancelled: nothing the app starts may outlive the
 * scope it was started in (the view model's, the repository's). Called from a test's `finally`, with `resetMain()` in a
 * `finally` of its own after it, so a scope that does not end never leaves the main dispatcher set for the next class;
 * [earlier] is what the test itself failed with, if it did: it stays the test's failure, this one added to it.
 */
fun endAndJoin(vararg scopes: CoroutineScope, limitMs: Long = 20_000, earlier: Throwable? = null) {
    scopes.forEach { it.cancel() }
    val running = runBlocking {
        scopes.firstNotNullOfOrNull { scope ->
            val job = scope.coroutineContext.job
            val ended = withTimeoutOrNull(limitMs) {
                job.join()
                true
            }
            if (ended == true) null else AssertionError("still running $limitMs ms after its scope was cancelled: ${job.children.toList()}")
        }
    } ?: return
    if (earlier == null) throw running
    earlier.addSuppressed(running)
}
