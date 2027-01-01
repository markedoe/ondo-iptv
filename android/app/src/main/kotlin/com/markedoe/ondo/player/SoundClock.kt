package com.markedoe.ondo.player

import android.media.AudioTimestamp
import android.media.AudioTrack
import androidx.annotation.OptIn
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioTrackAudioOutput
import androidx.media3.exoplayer.audio.ForwardingAudioOutput
import androidx.media3.exoplayer.audio.ForwardingAudioOutputProvider
import com.markedoe.ondo.diagnostics.DiagEvent
import com.markedoe.ondo.diagnostics.DiagnosticsSink
import com.markedoe.ondo.diagnostics.Word
import kotlin.math.abs

/**
 * Media3's audio outputs, those of a sound that goes out as it is (Dolby, DTS) given a clock that holds ([SoundClock]).
 * Decoded sound is counted by Android itself: its output is Media3's own, untouched.
 */
@OptIn(UnstableApi::class)
internal class SoundClockProvider(outputs: AudioOutputProvider, private val diagnostics: () -> DiagnosticsSink) : ForwardingAudioOutputProvider(outputs) {
    private var clock = Clock.DEFAULT
    private val before = SoundClock.Before()

    override fun setClock(clock: Clock) {
        this.clock = clock
        super.setClock(clock)
    }

    override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput {
        val output = super.getAudioOutput(config)
        if (Util.isEncodingLinearPcm(config.encoding) || config.isOffload || config.isTunneling) return output
        return SoundClock(output, (output as? AudioTrackAudioOutput)?.audioTrack, clock, before, diagnostics)
    }
}

/**
 * The clock of a sound that goes out as it is. How much of it was played is then asked of the device, not of Android,
 * and after a jump some devices still tell the count of what played before it, until the new one is past it. Media3
 * (1.11.1, and its main branch) takes a count past what was written for all of it heard: the film's clock runs ahead of
 * the sound by all that waits in the output (around a second), in steps, and pictures are thrown away at each.
 *
 * Nothing is heard faster than time goes, whatever is wrong with the count. So a position over [AHEAD_US] ahead of the
 * time played is not believed, and until it is right again the position is the time played, corrected by the output's
 * timestamp when that one is sane, and never past what was written. Any other position is given as it is.
 *
 * The output is not opened again to get rid of the count: that loses the sound it holds, and is what brought the count.
 * Media3 opens one output for each jump, so one of these lasts from a jump to the next.
 *
 * Playback thread.
 */
@OptIn(UnstableApi::class)
internal class SoundClock(
    output: AudioOutput,
    private val track: AudioTrack?,
    private val clock: Clock,
    private val before: Before,
    private val diagnostics: () -> DiagnosticsSink,
) : ForwardingAudioOutput(output) {
    /** The count the output before this one ended with: a stale count is that one. For the diagnostics. */
    class Before {
        var countUs: Long? = null
    }

    private enum class Until { RIGHT, LEFT }

    private var isPlaying = false
    private var isStopped = false
    private var isResumed = false
    private var speed = 1f

    /** When the position was last asked for, and the time played until then. */
    private var atUs = 0L
    private var playedUs = 0L

    /** What can have been heard at the most. A right count may be late for a while and come back to it: it never goes down for that. */
    private var limitUs = 0L

    /** The last position given, and the time played since. */
    private var heardUs = 0L
    private var isStale = false

    private val timestamp = AudioTimestamp()
    private var polledUs = 0L
    private var stampUs = NONE
    private var stampFramesUs = 0L
    private var hasUsedStamp = false
    private var lastCountUs = NONE

    /** How far the position given is behind the timestamp's: caught up little by little. */
    private var behindUs = 0L

    private var isSummed = false
    private var metUs = 0L
    private var met: Array<Pair<String, Any?>>? = null

    override fun play() {
        if (!isPlaying) {
            atUs = nowUs()
            isResumed = playedUs > 0
            stampUs = NONE
            behindUs = 0
        }
        isPlaying = true
        super.play()
    }

    override fun pause() {
        advance(nowUs())
        isPlaying = false
        super.pause()
    }

    override fun stop() {
        isStopped = true
        super.stop()
    }

    override fun setPlaybackParameters(playbackParams: PlaybackParameters) {
        advance(nowUs())
        super.setPlaybackParameters(playbackParams)
        // What the output took of it.
        speed = super.getPlaybackParameters().speed
    }

    override fun getPositionUs(): Long {
        val saidUs = super.getPositionUs()
        if (!isPlaying) return if (isStale) minOf(heardUs, saidUs) else saidUs
        val now = nowUs()
        advance(now)
        if (isStale) {
            heardUs = minOf(heardUs, saidUs)
            check(saidUs, now)
        } else {
            val isAhead = saidUs - limitUs > AHEAD_US
            // What came out while it paused.
            if (isResumed && !isAhead) limitUs = maxOf(limitUs, saidUs)
            isResumed = false
            // At the end of the film, Media3 counts the time itself.
            if (isAhead && !isStopped) meet(saidUs, now) else heardUs = saidUs
        }
        val givenUs = if (isStale) heardUs else saidUs
        if (!isSummed && playedUs >= SUMMED_US) sum(saidUs, givenUs, now)
        return givenUs
    }

    /** The time that went by is played. */
    private fun advance(now: Long) {
        if (!isPlaying) return
        val stepUs = ((now - atUs) * speed.toDouble()).toLong()
        atUs = now
        playedUs += stepUs
        // Two clocks are never quite at the same pace.
        limitUs += stepUs + stepUs / PACE
        val caughtUpUs = behindUs.coerceIn(-stepUs / SLEW, stepUs / SLEW)
        behindUs -= caughtUpUs
        heardUs += stepUs + caughtUpUs
    }

    override fun flush() {
        leave()
        super.flush()
        playedUs = 0
        heardUs = 0
        limitUs = 0
        behindUs = 0
        atUs = nowUs()
        isStopped = false
        isSummed = false
    }

    override fun release() {
        leave()
        super.release()
    }

    private fun meet(saidUs: Long, now: Long) {
        isStale = true
        hasUsedStamp = false
        lastCountUs = NONE
        metUs = playedUs
        // It may have gone ahead a little before it was known. Going back, the renderer holds its clock until then.
        heardUs = minOf(heardUs, limitUs)
        poll(now)
        if (diagnostics().isOn) {
            met = arrayOf(
                "countMs" to countUs()?.ms(), "beforeMs" to before.countUs?.ms(), "timestampMs" to stampedUs()?.ms(),
                "writtenMs" to saidUs.ms(), "elapsedMs" to playedUs.ms(), "leadMs" to (saidUs - limitUs).ms(),
            )
        }
    }

    private fun check(saidUs: Long, now: Long) {
        if (now - polledUs < POLL_US) return
        val isStamped = poll(now)
        // What the position has to be no further from than a picture to be right: the sound, or all it can be.
        val rightUs = if (isStamped) heardUs else maxOf(heardUs, limitUs)
        if (saidUs - rightUs > RIGHT_US) {
            lastCountUs = NONE
            return
        }
        // Everything written is played, a stale count goes by, or it is right again: only the last one moves, and not past what was written.
        val countUs = countUs()
        val isRight = countUs == null || (lastCountUs != NONE && countUs > lastCountUs && countUs <= saidUs + AHEAD_US)
        lastCountUs = countUs ?: NONE
        if (!isRight) return
        if (saidUs - heardUs <= RIGHT_US) end(Until.RIGHT) else behindUs = saidUs - heardUs
    }

    /**
     * Whether the output has a sane timestamp, which the position then goes to: it goes on at the pace of time since the last
     * one, and is neither past what can have been heard nor further behind than an output can hold.
     */
    private fun poll(now: Long): Boolean {
        polledUs = now
        val lastUs = stampUs
        val lastFramesUs = stampFramesUs
        behindUs = 0
        if (track == null || !track.getTimestamp(timestamp)) {
            stampUs = NONE
            return false
        }
        stampUs = timestamp.nanoTime / 1_000
        stampFramesUs = timestamp.framePosition.framesUs()
        if (lastUs == NONE || stampUs <= lastUs || stampNowUs() - stampUs !in 0..FRESH_US) return false
        if (abs(stampFramesUs - lastFramesUs - (stampUs - lastUs) * speed.toDouble()) > UNEVEN_US) return false
        val stampedUs = stampedUs() ?: return false
        if (stampedUs > limitUs + AHEAD_US || stampedUs < heardUs - LATE_US) return false
        // What came out while it paused.
        limitUs = maxOf(limitUs, stampedUs)
        behindUs = stampedUs - heardUs
        hasUsedStamp = true
        return true
    }

    /** Where the last timestamp says the sound is. */
    private fun stampedUs(): Long? = if (stampUs == NONE) null else stampFramesUs + ((stampNowUs() - stampUs) * speed.toDouble()).toLong()

    private fun countUs(): Long? = track?.let { (it.playbackHeadPosition.toLong() and 0xFFFFFFFFL).framesUs() }

    /** A jump, another track, or the player closed. */
    private fun leave() {
        advance(nowUs())
        if (isStale) end(Until.LEFT)
        before.countUs = if (diagnostics().isOn) countUs() else null
    }

    private fun end(until: Until) {
        isStale = false
        // Right again: what it says is what it is measured from.
        isResumed = true
        val said = met ?: return
        met = null
        diagnostics().event(
            DiagEvent.AUDIO_STALE_COUNT, *said, "did" to Word(if (hasUsedStamp) "TIMESTAMP" else "ELAPSED"),
            "lastedMs" to (playedUs - metUs).ms(), "until" to Word(until.name),
        )
    }

    /** Once an output: how the count of each jump is, right ones too. */
    private fun sum(saidUs: Long, givenUs: Long, now: Long) {
        isSummed = true
        val sink = diagnostics()
        if (!sink.isOn) return
        if (!isStale) {
            stampUs = NONE
            poll(now)
            behindUs = 0
        }
        sink.event(
            DiagEvent.AUDIO_CLOCK, "stale" to isStale, "leadMs" to (saidUs - playedUs).ms(), "givenMs" to (givenUs - playedUs).ms(), "elapsedMs" to playedUs.ms(),
            "countMs" to countUs()?.ms(), "beforeMs" to before.countUs?.ms(), "timestampMs" to stampedUs()?.ms(),
        )
    }

    private fun nowUs() = clock.elapsedRealtime() * 1_000

    /** The timestamp's own clock. */
    private fun stampNowUs() = clock.nanoTime() / 1_000
    private fun Long.framesUs() = this * 1_000_000 / sampleRate
    private fun Long.ms() = this / 1_000

    companion object {
        /** Further ahead than this of the time played, a position is wrong: what Media3's output also takes for a break. */
        const val AHEAD_US = 200_000L

        /** This close (a picture of a film), it is right again: Media3's own comes back to it little by little. */
        private const val RIGHT_US = 40_000L

        /**
         * The sound may have started late, or stopped for a while: the position given is then ahead of it by all the output
         * holds, which is over 2 s for a sound of a low bitrate. A timestamp further behind is not about this sound.
         */
        private const val LATE_US = 3_000_000L

        /** A thousandth, more than two clocks ever differ by: no film is long enough for a right count to look ahead. */
        private const val PACE = 1_000

        /** A tenth faster or slower at the most, as Media3 does. */
        private const val SLEW = 10
        private const val POLL_US = 250_000L
        private const val FRESH_US = 1_000_000L
        private const val UNEVEN_US = 20_000.0
        private const val SUMMED_US = 1_000_000L
        private const val NONE = Long.MIN_VALUE
    }
}
