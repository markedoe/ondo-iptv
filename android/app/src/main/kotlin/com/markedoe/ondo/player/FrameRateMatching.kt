package com.markedoe.ondo.player

import android.os.Build
import com.markedoe.ondo.diagnostics.DiagEvent
import com.markedoe.ondo.diagnostics.DiagnosticsSink
import com.markedoe.ondo.diagnostics.Word
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * A film on a TV at its own frame rate (24, 25, 50 frames a second…): the screen moves to a refresh rate that is a
 * multiple of it, so that the picture moves evenly. Android blanks the screen a moment for a switch that is not
 * seamless, and makes it only if the viewer allowed it (Match content frame rate, in the TV's settings): the player
 * then waits for the screen, as Google recommends for movies. Live channels keep the screen as it is: each channel
 * change would blank it.
 *
 * Before Android 12 no such setting exists and `Surface.setFrameRate` (Android 11) is a hint that only chooses among
 * modes the screen changes between without a cut. There the app asks for a display mode itself
 * (`WindowManager.LayoutParams.preferredDisplayModeId`, Android 6 to 11, [modeFor]), if the viewer turned it on in
 * Ondo's settings. The mode is the window's: Android goes back to its own when the window goes.
 */
object FrameRateMatching {
    /** A display mode: `Display.Mode`, for [modeFor]. */
    data class ScreenMode(val id: Int, val width: Int, val height: Int, val refreshRate: Float)

    /** Whether the app asks for the display mode itself, if the viewer turned it on: a TV before Android 12. */
    fun choosesMode(television: Boolean, sdk: Int = Build.VERSION.SDK_INT): Boolean = television && sdk < Build.VERSION_CODES.S

    /**
     * The mode for a film of [frameRate] pictures a second, null when not known: [ordinary], the screen's own, when it
     * shows the film evenly or no mode does; [current] when that one does (a second film of the same rate); else, at the
     * same resolution, the film's own rate, then a multiple of it, then the same within a thousandth (24 Hz for 23.976).
     * Below 48 Hz only 24 Hz is taken: at 25 or 30 the controls would drag for nothing, 50 and 60 show those films as evenly.
     */
    fun modeFor(frameRate: Double?, ordinary: ScreenMode, current: ScreenMode, modes: List<ScreenMode>): ScreenMode {
        val rate = frameRate?.toFloat() ?: return ordinary
        if (fits(ordinary.refreshRate, rate)) return ordinary
        fun sameSize(mode: ScreenMode) = mode.width == ordinary.width && mode.height == ordinary.height
        fun suits(mode: ScreenMode) = sameSize(mode) && fits(mode.refreshRate, rate) && (mode.refreshRate > SMOOTH_HZ || mode.refreshRate.roundToInt() == 24)
        if (suits(current)) return current
        fun pictures(mode: ScreenMode) = (mode.refreshRate / rate).roundToInt()
        fun error(mode: ScreenMode) = abs(mode.refreshRate / rate / pictures(mode) - 1)
        return modes.filter(::suits)
            .minWithOrNull(compareBy({ error(it) > EXACT }, ::pictures, ::error)) ?: ordinary
    }

    /** Closer than this, a mode is at the film's rate or a multiple of it: 24 and 23.976 are a thousandth apart. */
    private const val EXACT = 0.0004f

    /** A little under 48 Hz (47.952): from here on the controls move well. */
    private const val SMOOTH_HZ = 47.5f

    enum class Plan {
        /** Nothing to ask: a live channel, or the frame rate is not known. */
        NONE,

        /** The frame rate is told to Android, which changes the screen only where it is seamless. */
        SEAMLESS,

        /** The screen switches: the player pauses until it has. */
        SWITCH,
    }

    /** How long the player waits for the screen at most, and once it switched (it may still be dark). */
    const val WAIT_MS = 5_000L
    const val SETTLE_MS = 1_500L

    /** So long after a switch, an output of sound said to be gone is the screen's, on its way back. */
    const val SOUND_BACK_MS = 5_000L

    /**
     * What to do for a video of [frameRate] frames a second, [long] (a film, an episode, a replay), on a screen at
     * [refreshRate] that offers [refreshRates] at its resolution; [viewerAllows]: Match content frame rate is on.
     */
    fun plan(frameRate: Float, long: Boolean, refreshRate: Float, refreshRates: List<Float>, viewerAllows: Boolean): Plan {
        if (!long || frameRate < 1f) return Plan.NONE
        if (fits(refreshRate, frameRate) || !viewerAllows || refreshRates.none { fits(it, frameRate) }) return Plan.SEAMLESS
        return Plan.SWITCH
    }

    /** Whether a screen at [refreshRate] shows [frameRate] evenly: a whole number of refreshes per frame. */
    fun fits(refreshRate: Float, frameRate: Float): Boolean {
        if (frameRate < 1f || refreshRate < frameRate * 0.99f) return false
        val ratio = refreshRate / frameRate
        // 23.976 frames on 24 Hz, 59.94 Hz on 60 frames: within a thousandth.
        return abs(ratio - ratio.roundToInt()) <= 0.002f * ratio
    }
}

/**
 * The screen's own mode while the player asks for another one, for the whole app: the next film may open before the
 * screen is back from the one just closed, and would take that film's mode for the screen's own.
 */
internal object OrdinaryScreen {
    /** The screen has long gone back to its own mode by then, or stays where it is. */
    const val GIVING_BACK_MS = 10_000L

    private var mode: FrameRateMatching.ScreenMode? = null
    private var asker: Any? = null
    private var givenBackAt = 0L

    /** The screen's own mode, [current] being the one it is in at [now]. */
    fun mode(current: FrameRateMatching.ScreenMode, now: Long): FrameRateMatching.ScreenMode {
        if (asker == null && now - givenBackAt !in 0..GIVING_BACK_MS) mode = null
        return mode ?: current
    }

    /** [by] asks the screen for another mode than [ordinary]. */
    fun left(by: Any, ordinary: FrameRateMatching.ScreenMode) {
        asker = by
        mode = ordinary
    }

    /** [by] asks for nothing any more; whoever asked since keeps what it asked for. */
    fun givenBack(by: Any, now: Long) {
        if (asker !== by) return
        asker = null
        givenBackAt = now
    }
}

/** Live diagnostics: the display mode chosen for a film on a TV before Android 12, with the time the screen took. */
internal object ScreenModeDiagnostics {
    /** [asked]: null when the screen stays as it is. */
    fun tell(
        diagnostics: DiagnosticsSink,
        filmRate: Double?,
        source: String,
        before: FrameRateMatching.ScreenMode,
        asked: FrameRateMatching.ScreenMode?,
        obtained: FrameRateMatching.ScreenMode,
        tookMs: Long,
    ) {
        if (!diagnostics.isOn) return
        diagnostics.event(
            DiagEvent.SCREEN_MODE, "filmRate" to filmRate, "source" to Word(source), "width" to before.width, "height" to before.height,
            "beforeHz" to before.refreshRate, "askedHz" to asked?.refreshRate, "obtainedHz" to obtained.refreshRate, "tookMs" to tookMs,
        )
    }
}
