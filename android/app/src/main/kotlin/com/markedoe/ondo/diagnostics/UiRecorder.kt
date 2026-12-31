package com.markedoe.ondo.diagnostics

import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.FrameMetrics
import android.view.KeyEvent
import android.view.Window
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * How smooth a window is while a session runs: Android's own measure of each frame drawn (`FrameMetrics`, delivered on a
 * thread of this recorder), counted and said every few seconds while something moves ([FrameStats]), and the time from
 * a key of the remote to the frame that shows its effect. Made and stopped on the main thread, by the activity.
 */
class UiRecorder(private val window: Window, sink: DiagnosticsSink) {
    private val thread = HandlerThread("ondo-diag-frames").apply { start() }
    private val handler = Handler(thread.looper)
    private val stats = FrameStats(sink, screen = { Diag.screen }, refreshHz = window.decorView.display?.refreshRate ?: 60f)

    private val listener = Window.OnFrameMetricsAvailableListener { _, metrics, lost ->
        // The window's first frame is laid out from nothing: no measure of a movement.
        if (metrics.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1L) return@OnFrameMetricsAvailableListener
        val vsync = metrics.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP)
        val total = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
        val ui = metrics.getMetric(FrameMetrics.INPUT_HANDLING_DURATION) + metrics.getMetric(FrameMetrics.ANIMATION_DURATION) +
            metrics.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION) + metrics.getMetric(FrameMetrics.DRAW_DURATION)
        stats.frame(startNanos = vsync + metrics.getMetric(FrameMetrics.UNKNOWN_DELAY_DURATION), endNanos = vsync + total, totalNanos = total, uiNanos = ui, lost = lost)
    }

    private val summary = object : Runnable {
        override fun run() {
            stats.send()
            handler.postDelayed(this, PERIOD_MS)
        }
    }

    init {
        // A window that draws without the graphics chip has no such measure: the keys and the rest go on.
        runCatching { window.addOnFrameMetricsAvailableListener(listener, handler) }
        handler.postDelayed(summary, PERIOD_MS)
    }

    /** [event] goes where it goes ([dispatch], whose answer is returned): timed from its press to the frame that shows it. */
    fun key(event: KeyEvent, dispatch: () -> Boolean): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) return dispatch()
        val pressed = event.eventTime * 1_000_000L
        Diag.lastKeyNanos = pressed
        val answer = dispatch()
        stats.key(event.keyCode, pressedNanos = pressed, handledNanos = System.nanoTime())
        return answer
    }

    /** The activity is no longer on screen: a key that opened another one gets no frame here. */
    fun left() = stats.left()

    fun stop() {
        runCatching { window.removeOnFrameMetricsAvailableListener(listener) }
        handler.removeCallbacks(summary)
        thread.quitSafely()
    }

    private companion object {
        const val PERIOD_MS = 5_000L
    }
}

/**
 * The frames and the keys of a window, counted: `frames` and `keys` each say a few seconds of one screen, `key.slow` one
 * key that took more than [SLOW_KEY_MS]. Times are [System.nanoTime]'s. Any thread.
 */
class FrameStats(private val sink: DiagnosticsSink, private val screen: () -> String, refreshHz: Float) {
    /** A frame is slow past two refreshes of the screen (what JankStats takes when Android gives no deadline), frozen past 700 ms. */
    private val slowNanos = (2_000_000_000L / refreshHz.coerceAtLeast(1f)).toLong()

    private class Key(val name: String, val screen: String, val pressed: Long, val handled: Long)

    private val totals = Durations()
    private val ui = Durations()
    private val keys = Durations()
    private var current = ""
    private var slow = 0
    private var frozen = 0
    private var lost = 0
    private var vertical = 0
    private var horizontal = 0
    private var otherKeys = 0
    private var withoutFrame = 0
    private var pending: Key? = null

    @Synchronized
    fun frame(startNanos: Long, endNanos: Long, totalNanos: Long, uiNanos: Long, lost: Int) {
        onScreen()
        totals.add(totalNanos / 1_000_000L)
        ui.add(uiNanos / 1_000_000L)
        if (totalNanos > slowNanos) slow++
        if (totalNanos > FROZEN_NANOS) frozen++
        this.lost += lost
        val key = pending ?: return
        // The first frame begun after the key was answered is the one that shows it.
        if (startNanos < key.handled) return
        pending = null
        // It changed nothing: this frame is another thing's, seconds later on a page that stands still.
        if (startNanos - key.handled > SHOWN_WITHIN_NANOS) {
            withoutFrame++
            return
        }
        val ms = (endNanos - key.pressed) / 1_000_000L
        keys.add(ms)
        if (ms > SLOW_KEY_MS) {
            sink.event(DiagEvent.KEY_SLOW, "screen" to Word(key.screen), "key" to Word(key.name), "ms" to ms, "handledMs" to (key.handled - key.pressed) / 1_000_000L)
        }
    }

    @Synchronized
    fun key(code: Int, pressedNanos: Long, handledNanos: Long) {
        onScreen()
        when (code) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> vertical++
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> horizontal++
            else -> otherKeys++
        }
        val before = pending
        // Keys that come faster than the frames are shown by the same one: the first of them waited longest.
        if (before != null && handledNanos - before.handled < NO_FRAME_NANOS) return
        if (before != null) withoutFrame++
        pending = Key(name(code), current, pressedNanos, handledNanos)
    }

    /**
     * The window is no longer drawn: the key that waits for its frame is let go. OK on a film would otherwise be timed to
     * the first frame of Home after the film, minutes later.
     */
    @Synchronized
    fun left() {
        pending = null
    }

    /** The summary since the last one, if anything moved. */
    @Synchronized
    fun send() {
        val uiTimes = ui.take()
        totals.take()?.let { all ->
            sink.event(
                DiagEvent.FRAMES, "screen" to Word(current), *all.fields(), "slow" to slow, "frozen" to frozen, "uiP95Ms" to uiTimes?.p95, "uiMaxMs" to uiTimes?.max, "lost" to lost,
            )
        }
        val shown = keys.take()
        if (vertical + horizontal + otherKeys > 0 || shown != null) {
            sink.event(
                DiagEvent.KEYS, "screen" to Word(current), "vertical" to vertical, "horizontal" to horizontal, "other" to otherKeys,
                "measured" to (shown?.count ?: 0), "p50Ms" to shown?.p50, "p95Ms" to shown?.p95, "maxMs" to shown?.max, "withoutFrame" to withoutFrame,
            )
        }
        slow = 0
        frozen = 0
        lost = 0
        vertical = 0
        horizontal = 0
        otherKeys = 0
        withoutFrame = 0
    }

    /** Another screen: what was counted is the one left's. */
    private fun onScreen() {
        val now = screen()
        if (now == current) return
        send()
        current = now
    }

    private fun name(code: Int): String = when (code) {
        KeyEvent.KEYCODE_DPAD_UP -> "up"
        KeyEvent.KEYCODE_DPAD_DOWN -> "down"
        KeyEvent.KEYCODE_DPAD_LEFT -> "left"
        KeyEvent.KEYCODE_DPAD_RIGHT -> "right"
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> "ok"
        KeyEvent.KEYCODE_BACK -> "back"
        KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_CHANNEL_DOWN -> "channel"
        // Never which one: it may be a letter typed.
        else -> "other"
    }

    companion object {
        const val SLOW_KEY_MS = 200L
        private const val FROZEN_NANOS = 700_000_000L

        /** A key with no frame this long after it changed nothing on screen. */
        private const val NO_FRAME_NANOS = 100_000_000L

        /** A frame begun later than this after a key does not show that key. */
        private const val SHOWN_WITHIN_NANOS = 1_000_000_000L
    }
}

/**
 * The main thread's stalls: a thread of its own asks it for an answer ten times a second, and says each one that took more
 * than [STALL_MS], with where the main thread was meanwhile (class and method names and lines of code).
 */
class MainThreadWatch(
    private val sink: DiagnosticsSink,
    private val main: Handler = Handler(Looper.getMainLooper()),
    private val stack: () -> Array<StackTraceElement> = { Looper.getMainLooper().thread.stackTrace },
) {
    @Volatile private var running = true

    /** What it returns stops it. */
    fun start(): () -> Unit {
        val thread = Thread({ runCatching { while (running) { ask(); Thread.sleep(PERIOD_MS) } } }, "ondo-diag-main")
        thread.isDaemon = true
        thread.start()
        return {
            running = false
            thread.interrupt()
        }
    }

    /** Asks the main thread once, and waits for its answer. */
    internal fun ask() {
        val asked = System.nanoTime()
        val answered = CountDownLatch(1)
        if (!main.post { answered.countDown() }) return
        if (answered.await(STALL_MS, TimeUnit.MILLISECONDS)) return
        val stacks = arrayListOf(stack())
        while (!answered.await(STALL_MS, TimeUnit.MILLISECONDS)) {
            if (!running) return
            // One more, later in a long stall: is it still in the same place?
            if (stacks.size < STACKS && (System.nanoTime() - asked) / 1_000_000L > LONG_STALL_MS) stacks += stack()
        }
        stalled((System.nanoTime() - asked) / 1_000_000L, stacks)
    }

    internal fun stalled(ms: Long, stacks: List<Array<StackTraceElement>>) = sink.event(
        DiagEvent.MAIN_STALL,
        "screen" to Word(Diag.screen),
        "ms" to ms,
        "scrolling" to Diag.scrolling,
        "stacks" to stacks.map { lines(it) },
    )

    companion object {
        const val STALL_MS = 250L
        private const val LONG_STALL_MS = 1_000L
        private const val PERIOD_MS = 100L
        private const val STACKS = 2
        private const val OWN = "com.markedoe.ondo."

        /** Where a stack is: its top [TOP] lines, then the app's own below them, [LINES] in all (an event holds 4 KiB). */
        internal fun lines(stack: Array<StackTraceElement>): List<Word> =
            (stack.take(TOP) + stack.drop(TOP).filter { it.className.startsWith(OWN) }).take(LINES)
                .map { Word("${it.className}.${it.methodName} ${it.lineNumber}".takeLast(LINE_LENGTH)) }

        private const val TOP = 6
        private const val LINES = 14
        private const val LINE_LENGTH = 110
    }
}
