package com.markedoe.ondo.player

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.media.PlaybackParams
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer

/**
 * What Media3's own output writes a Dolby sound to: plays it in the test's time, [pace] times as fast, and its count never
 * goes under [staleUs], what played before the jump. [written] and [heard]: each sound, by where it starts in what was written.
 */
internal class SoundDevice(
    private val staleUs: Long = 0,
    private val stamp: Stamp = Stamp.RIGHT,
    private val pace: Double = 1.0,
    private val fault: Fault = Fault(),
    private val written: (bytes: ByteArray, startUs: Long) -> Unit = { _, _ -> },
    private val heard: (startUs: Long, atMs: Long) -> Unit = { _, _ -> },
) : AudioTrack(
    AudioAttributes.Builder().build(), AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build(),
    64_000, MODE_STREAM, 1,
) {
    enum class Stamp { NONE, RIGHT, STALE, FROZEN }

    /** [latencyMs] to start, silent [silentMs] and [againMs] after it was first asked to play; [count]: what it says, from that time and what is heard. */
    class Fault(
        val latencyMs: Long = 50,
        val silentMs: LongRange = LongRange.EMPTY,
        val againMs: LongRange = LongRange.EMPTY,
        val count: (ms: Long, heardUs: Long) -> Long = { _, us -> us },
    )

    private var state = PLAYSTATE_STOPPED
    private var isEnding = false
    private var writtenFrames = 0L
    private var playedFrames = 0.0
    private var atMs = 0L
    private var startedMs = -1L
    private var speed = 1f
    private val waiting = ArrayDeque<Long>()
    var reads = 0

    val heardUs: Long get() {
        tick()
        return (playedFrames * 1_000_000 / RATE).toLong()
    }

    private fun tick() {
        val now = SystemClock.elapsedRealtime()
        if (state != PLAYSTATE_PLAYING && !isEnding) return
        while (atMs < now) {
            // The whole time, or up to where a silence begins or ends.
            val since = atMs - startedMs
            val nextMs = listOf(fault.silentMs, fault.againMs).filter { !it.isEmpty() }.flatMap { listOf(it.first, it.last) }
                .filter { it > since && it < Long.MAX_VALUE }.minOfOrNull { startedMs + it } ?: now
            val toMs = minOf(now, nextMs)
            val isSilent = listOf(fault.silentMs, fault.againMs).any { !it.isEmpty() && since >= it.first && since < it.last }
            if (!isSilent) {
                val frames = playedFrames + (toMs - atMs) * RATE / 1_000.0 * pace * speed
                playedFrames = minOf(writtenFrames.toDouble(), frames)
                while (waiting.isNotEmpty() && waiting.first() <= playedFrames) {
                    val start = waiting.removeFirst()
                    heard(start * 1_000_000 / RATE, toMs - ((playedFrames - start) * 1_000 / RATE).toLong())
                }
            }
            atMs = toMs
        }
    }

    override fun play() {
        tick()
        val now = SystemClock.elapsedRealtime()
        if (startedMs < 0) startedMs = now
        if (state != PLAYSTATE_PLAYING) atMs = now + fault.latencyMs
        state = PLAYSTATE_PLAYING
    }

    override fun pause() {
        tick()
        state = PLAYSTATE_PAUSED
    }

    override fun stop() {
        tick()
        isEnding = true
        state = PLAYSTATE_STOPPED
    }

    override fun getPlayState() = state
    override fun flush() = Unit
    override fun release() = Unit
    override fun getSampleRate() = RATE
    override fun getUnderrunCount() = 0
    override fun isOffloadedPlayback() = false
    override fun getBufferSizeInFrames() = 64_000
    override fun setVolume(gain: Float) = SUCCESS

    override fun write(audioData: ByteBuffer, sizeInBytes: Int, writeMode: Int): Int {
        tick()
        if (writtenFrames + FRAMES - playedFrames > ROOM_US * RATE / 1_000_000) return 0
        written(ByteArray(sizeInBytes).also(audioData::get), writtenFrames * 1_000_000 / RATE)
        waiting += writtenFrames
        writtenFrames += FRAMES
        return sizeInBytes
    }

    override fun getPlaybackHeadPosition(): Int {
        reads++
        return (maxOf(staleUs, fault.count(SystemClock.elapsedRealtime() - startedMs, heardUs)) * RATE / 1_000_000).toInt()
    }

    override fun getTimestamp(timestamp: AudioTimestamp): Boolean {
        reads++
        tick()
        if (stamp == Stamp.NONE || state != PLAYSTATE_PLAYING || playedFrames == 0.0) return false
        timestamp.nanoTime = SoundTestClock.nanoTime()
        timestamp.framePosition = when (stamp) {
            Stamp.STALE -> staleUs * RATE / 1_000_000 + playedFrames.toLong()
            Stamp.FROZEN -> 1_000
            else -> playedFrames.toLong()
        }
        return true
    }

    override fun setPlaybackParams(params: PlaybackParams) {
        tick()
        speed = params.speed
    }

    override fun getPlaybackParams(): PlaybackParams = PlaybackParams().setSpeed(speed).setPitch(1f)

    companion object {
        const val RATE = 48_000
        const val FRAMES = 1_536

        /** How much it takes ahead. */
        const val ROOM_US = 900_000L
    }
}

/** The test's time. Media3 also reads the real one, and wants no timestamp older than that. */
@OptIn(UnstableApi::class)
internal object SoundTestClock : Clock by Clock.DEFAULT {
    private val startNs = (System.nanoTime() / 1_000_000_000 + 86_400) * 1_000_000_000
    override fun elapsedRealtime() = SystemClock.elapsedRealtime()
    override fun nanoTime() = startNs + elapsedRealtime() * 1_000_000
}
