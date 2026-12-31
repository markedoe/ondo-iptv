package com.markedoe.ondo.player

import kotlin.math.abs

/**
 * A player that should play and does not, whatever the cause: meant to play, enough of the stream ahead of the picture,
 * and nothing moves. ExoPlayer says no error then: one of its renderers never becomes ready (a sound that never comes, a
 * decoder or an audio output that gives nothing), and it waits with its buffer full, for good. For a film, an episode, a
 * replay and a channel alike; what is done about it is `PlaybackRecovery`'s and [LiveRecovery.stuck]'s to say.
 *
 * A pause, a seek, a stream slow to come (nothing much ahead) and a decoder still working its way to the picture asked
 * for are none of this.
 */
class StuckPlayer {
    /** What the player says of itself, twice a second. */
    data class Sample(
        val nowMs: Long,
        /** Where the picture is in the stream. */
        val positionSeconds: Double,
        /** The pictures drawn, dropped and skipped so far: a decoder at work moves them. */
        val pictures: Long,
        /** How much is loaded ahead of the picture. */
        val aheadMs: Long,
        val loading: Boolean,
        val wantsToPlay: Boolean,
        /** A channel: near its edge there is nothing more to load, and little ahead is an ordinary wait. */
        val live: Boolean = false,
        val sound: Sound = Sound.PLAYS,
    )

    enum class Sound {
        /** It comes out, or there is none to wait for, or no picture shows yet. */
        PLAYS,

        /**
         * A picture shows and no sound ever came out. The counts do not say why: none in the stream, a decoder that gives
         * none, or an output that is only slow to open (a TV or an amplifier agreeing on the sound sent as it is, a film
         * resumed in the middle, whose first sound is skipped).
         */
        SILENT,
    }

    enum class Verdict { FINE, STUCK, WITHOUT_SOUND }

    private var last: Sample? = null
    private var stillMs = 0L
    private var moves = 0

    /** The steps already asked for since the picture last moved. */
    private var steps = 0

    /** Another title, or Try Again. */
    fun reset() {
        last = null
        stillMs = 0
        moves = 0
        steps = 0
    }

    /** [Verdict.STUCK] or [Verdict.WITHOUT_SOUND] once per wait: the next one is counted from there. */
    fun sample(now: Sample): Verdict {
        val before = last
        last = now
        val moved = before == null || abs(now.positionSeconds - before.positionSeconds) > MOVED
        if (moved && before != null) {
            moves += 1
            if (moves >= PLAYS_AGAIN) steps = 0
        } else {
            moves = 0
        }
        // The player waits for 10 s ahead at most (Settings, Buffer); once it stopped loading a film, it waits for nothing more.
        val enough = now.aheadMs >= ENOUGH_MS || (!now.live && !now.loading && now.aheadMs >= ENOUGH_LOADED_MS)
        if (moved || before == null || !now.wantsToPlay || !enough || now.pictures != before.pictures) {
            stillMs = 0
            return Verdict.FINE
        }
        val gap = now.nowMs - before.nowMs
        if (gap <= MAX_GAP_MS) stillMs += gap
        if (stillMs < if (steps == 0) STUCK_MS else AGAIN_MS) return Verdict.FINE
        stillMs = 0
        // Its decoder or the audio output may be at fault: a seek and a new player come first.
        if (now.sound == Sound.SILENT && steps >= SILENT_AFTER) return Verdict.WITHOUT_SOUND
        steps += 1
        return Verdict.STUCK
    }

    companion object {
        /** Nothing moved for this long, with enough ahead: the player is stuck. */
        const val STUCK_MS = 8_000L

        /** The same after a first step was tried: what is known to be stuck is waited for less. */
        const val AGAIN_MS = 5_000L

        /** More than the longest wait the player may be set to before it plays (10 s). */
        const val ENOUGH_MS = 12_000L

        private const val ENOUGH_LOADED_MS = 2_000L

        /** The steps before a picture whose sound does not come is played without it. */
        private const val SILENT_AFTER = 2

        /** The picture moved: more than this many seconds between two samples. */
        private const val MOVED = 0.05

        /** So many samples moving in a row: it plays, the steps are forgotten (a seek moves it once). */
        private const val PLAYS_AGAIN = 6

        /**
         * Samples come twice a second: further apart than this, the app itself was stopped (its memory read or collected,
         * the device asleep), the player with it, and that time says nothing of the player.
         */
        private const val MAX_GAP_MS = 1_000L
    }
}
