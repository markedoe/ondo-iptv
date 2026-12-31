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
        val sound: Sound = Sound.PLAYS,
    )

    enum class Sound {
        /** It comes out, or there is none to wait for, or no picture shows yet. */
        PLAYS,

        /** A picture shows, and the stream brings no sound for it: nothing to decode, or only what is from before it. */
        ABSENT,

        /** A picture shows, sound goes to its decoder, and none ever came out. */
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
        // The player waits for 10 s ahead at most (Settings, Buffer); once it stopped loading, it waits for nothing more.
        val enough = now.aheadMs >= ENOUGH_MS || (!now.loading && now.aheadMs >= ENOUGH_LOADED_MS)
        if (moved || before == null || !now.wantsToPlay || !enough || now.pictures != before.pictures) {
            stillMs = 0
            return Verdict.FINE
        }
        val gap = now.nowMs - before.nowMs
        if (gap <= MAX_GAP_MS) stillMs += gap
        val withoutSound = when (now.sound) {
            Sound.PLAYS -> false
            Sound.ABSENT -> stillMs >= ABSENT_MS
            // Its decoder or the audio output may be at fault: a seek and a new player come first.
            Sound.SILENT -> steps >= SILENT_AFTER && stillMs >= AGAIN_MS
        }
        if (!withoutSound && stillMs < if (steps == 0) STUCK_MS else AGAIN_MS) return Verdict.FINE
        stillMs = 0
        if (withoutSound) return Verdict.WITHOUT_SOUND
        steps += 1
        return Verdict.STUCK
    }

    companion object {
        /** Nothing moved for this long, with enough ahead: the player is stuck. */
        const val STUCK_MS = 8_000L

        /** The same after a first step was tried: what is known to be stuck is waited for less. */
        const val AGAIN_MS = 5_000L

        /** A picture whose sound does not come is played without it after this long. */
        const val ABSENT_MS = 3_000L

        /** More than the longest wait the player may be set to before it plays (10 s). */
        const val ENOUGH_MS = 12_000L

        private const val ENOUGH_LOADED_MS = 2_000L

        private const val SILENT_AFTER = 2

        /** The picture moved: more than this many seconds between two samples. */
        private const val MOVED = 0.05

        /** So many samples moving in a row: it plays, the steps are forgotten (a seek moves it once). */
        private const val PLAYS_AGAIN = 6

        /**
         * Samples come twice a second: further apart than this, the app itself was stopped (its memory being collected,
         * the device asleep), the player with it, and that time says nothing of the player.
         */
        private const val MAX_GAP_MS = 1_000L
    }
}
