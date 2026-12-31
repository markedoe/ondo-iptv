package com.markedoe.ondo.diagnostics

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.delay

/** What a page shows. */
enum class PageState { OPENING, LOADING, CONTENT, EMPTY, ERROR }

/**
 * A page of the app while it is open, by its kind (`MovieDetail`) and its title: opened, each state it leaves
 * and how long that lasted, closed. A page shows its content unless something in it says otherwise ([PageMark]).
 * Main thread.
 */
class PageWatch(private val page: String, private val clock: () -> Long = SystemClock::elapsedRealtime) {
    private var openedAt = 0L
    private var since = 0L
    private var state = PageState.OPENING
    private var drawn = false

    /** What it is about: a film's page, its title. */
    var title: String? = null
    private val marks = ArrayList<PageState>()

    fun opened() {
        Diag.page = page
        openedAt = clock()
        since = openedAt
        Diag.event(DiagEvent.PAGE_OPEN, "page" to Word(page))
    }

    fun enter(mark: PageState) {
        marks += mark
        update()
    }

    fun leave(mark: PageState) {
        marks -= mark
        update()
    }

    /** Its first frame was drawn: with no mark on it, it shows its content. */
    fun drawn() {
        drawn = true
        update()
    }

    fun closed() = Diag.event(DiagEvent.PAGE_CLOSE, "page" to Word(page), "title" to title?.let { Title(it) }, "state" to state, "openMs" to clock() - openedAt)

    /** Still without anything to show [STUCK_MS] after it opened. */
    fun checkStuck() {
        if (state == PageState.OPENING || state == PageState.LOADING) Diag.event(DiagEvent.PAGE_STUCK, "page" to Word(page), "state" to state, "openMs" to clock() - openedAt)
    }

    private fun update() {
        val next = marks.lastOrNull() ?: if (drawn) PageState.CONTENT else return
        if (next == state) return
        val now = clock()
        Diag.event(DiagEvent.PAGE_STATE, "page" to Word(page), "title" to title?.let { Title(it) }, "from" to state, "to" to next, "afterMs" to now - since, "sinceOpenMs" to now - openedAt)
        state = next
        since = now
    }

    companion object {
        const val STUCK_MS = 5_000L
    }
}

/** The page around, for the parts of it that say what it shows; null in an ordinary build. */
val LocalPageWatch = staticCompositionLocalOf<PageWatch?> { null }

/** The watch of a page of kind [page], for as long as it is on screen; null in an ordinary build. */
@Composable
fun rememberPageWatch(page: String): PageWatch? {
    if (!Diag.keeps) return null
    val watch = remember { PageWatch(page) }
    DisposableEffect(watch) {
        watch.opened()
        onDispose { watch.closed() }
    }
    LaunchedEffect(watch) {
        withFrameNanos { }
        watch.drawn()
        delay(PageWatch.STUCK_MS)
        watch.checkStuck()
    }
    return watch
}

/** The page around shows [state] for as long as this is in it. */
@Composable
fun PageMark(state: PageState) {
    val watch = LocalPageWatch.current ?: return
    DisposableEffect(watch, state) {
        watch.enter(state)
        onDispose { watch.leave(state) }
    }
}
