package com.markedoe.ondo.player

import android.media.AudioFormat
import android.media.AudioTrack
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioTrackAudioOutput
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.ForwardingAudioOutput
import androidx.test.core.app.ApplicationProvider
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.diagnostics.DiagEvent
import com.markedoe.ondo.diagnostics.DiagnosticsSink
import com.markedoe.ondo.diagnostics.Word
import com.markedoe.ondo.player.SoundDevice.Stamp
import java.nio.ByteBuffer
import java.time.Duration
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowSystemClock

/** The clock of a sound that goes out as it is, over Media3's own output and a device whose count may be the one of before the jump. */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
class SoundClockTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private class Told(private val on: Boolean = true) {
        val events = mutableListOf<Pair<DiagEvent, Map<String, Any?>>>()
        val sink = object : DiagnosticsSink {
            override val isOn get() = on
            override fun event(type: DiagEvent, vararg fields: Pair<String, Any?>) {
                events += type to fields.toMap()
            }
        }

        fun of(type: DiagEvent) = events.filter { it.first == type }.map { it.second }
    }

    private fun config(encoding: Int) = AudioOutputProvider.OutputConfig.Builder().setEncoding(encoding).setSampleRate(SoundDevice.RATE).setChannelMask(12).setBufferSize(64_000).build()

    /** One output for each jump, as Media3's sink asks for them: [ours], or Media3's alone. */
    private inner class Sound(private val ours: Boolean, private val encoding: Int = C.ENCODING_AC3, told: Told = Told(false), private val stamp: Stamp = Stamp.RIGHT, private val pace: Double = 1.0, private val fault: SoundDevice.Fault = SoundDevice.Fault()) {
        lateinit var device: SoundDevice
        lateinit var output: AudioOutput
        private var next: SoundDevice? = null
        private val media3 = object : AudioOutputProvider by AudioTrackAudioOutputProvider.Builder(ApplicationProvider.getApplicationContext()).build() {
            override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput = AudioTrackAudioOutput(requireNotNull(next), config, null, SoundTestClock)
        }
        private val provider = if (ours) SoundClockProvider(media3) { told.sink } else media3

        init {
            provider.setClock(SoundTestClock)
        }

        private val frame = ByteBuffer.allocate(64).apply {
            // What tells E-AC-3, and its six blocks.
            if (encoding == C.ENCODING_E_AC3) put(4, 0x30).put(5, 0x80.toByte())
        }
        var written = 0

        /** The position given and what is heard, each time it is asked. */
        val reads = mutableListOf<Pair<Long, Long>>()

        fun jump(staleUs: Long = 0) {
            next = SoundDevice(staleUs, stamp, pace, fault).also { device = it }
            output = provider.getAudioOutput(config(encoding))
            written = 0
        }

        fun fill(frames: Int = Int.MAX_VALUE) {
            repeat(frames) {
                frame.rewind()
                if (!output.write(frame, 1, 0)) return
                written++
            }
        }

        fun read(): Long = output.positionUs.also { reads += it to device.heardUs }

        fun run(ms: Long, stepMs: Long = 10, fills: Boolean = true) {
            repeat((ms / stepMs).toInt()) {
                if (fills) fill()
                read()
                ShadowSystemClock.advanceBy(Duration.ofMillis(stepMs))
            }
        }

        fun offMs() = reads.maxOf { abs(it.first - it.second) } / 1_000

        /** How far from what is heard at the end. */
        fun endsOffMs() = abs(output.positionUs - device.heardUs) / 1_000

        fun assertHolds(what: String) {
            assertTrue("$what: ${offMs()} ms from what is heard", offMs() <= 100)
            reads.zipWithNext { a, b -> assertTrue("$what: $a then $b", b.first >= a.first - 20_000) }
        }
    }

    /** The cause: when a newer Media3 no longer does it, this fails, and [SoundClock] can go. */
    @Test
    fun media3AloneTakesWhatIsWrittenForHeard() {
        val sound = Sound(ours = false).apply { jump(staleUs = 60_000_000); fill(); output.play(); run(5_000) }
        assertTrue("${sound.offMs()} ms", sound.offMs() > 800)
        assertTrue("in steps of a frame", sound.reads.all { it.first % 32_000 == 0L })
    }

    @Test
    fun aCountHeldFromBeforeTheJumpDoesNotDriveTheClock() {
        for (encoding in listOf(C.ENCODING_AC3, C.ENCODING_E_AC3)) for (stamp in Stamp.entries) for (full in listOf(true, false)) {
            val sound = Sound(ours = true, encoding, stamp = stamp).apply { jump(staleUs = 60_000_000); if (full) fill(); output.play(); run(40_000) }
            sound.assertHolds("$encoding, $stamp, $full")
        }
    }

    @Test
    fun theCountIsBelievedAgainOnceRight() {
        for (stamp in Stamp.entries) {
            val sound = Sound(ours = true, stamp = stamp).apply { jump(staleUs = 4_000_000); fill(); output.play(); run(20_000) }
            sound.assertHolds("$stamp")
            assertTrue("$stamp", abs(sound.reads.last().first - sound.reads.last().second) < 25_000)
        }
    }

    /** Side by side with Media3's: the same positions to the microsecond, and not one more question to the device. */
    @Test
    fun aRightCountIsGivenAsItIs() {
        for (stamp in listOf(Stamp.RIGHT, Stamp.NONE)) for (pace in listOf(1.0, 1.0002, 0.9998)) {
            val sounds = listOf(Sound(ours = false, stamp = stamp, pace = pace), Sound(ours = true, stamp = stamp, pace = pace))
            fun both(what: Sound.() -> Unit) = sounds.forEach(what)
            fun together(ms: Long, stepMs: Long = 10) = repeat((ms / stepMs).toInt()) {
                both { fill(); read() }
                ShadowSystemClock.advanceBy(Duration.ofMillis(stepMs))
            }
            repeat(3) {
                both { jump() }
                together(100)
                both { output.play() }
                together(2_000)
                repeat(30) {
                    both { output.pause() }
                    together(300)
                    both { output.play() }
                    together(500)
                }
            }
            // A whole film, without a pause.
            together(3 * 3_600_000L, stepMs = 200)
            // Nothing comes for a while, then more, then the end.
            repeat(500) {
                both { read() }
                ShadowSystemClock.advanceBy(Duration.ofMillis(10))
            }
            together(2_000)
            both { output.stop() }
            repeat(200) {
                both { read() }
                ShadowSystemClock.advanceBy(Duration.ofMillis(10))
            }
            both { output.release() }
            assertEquals("$stamp, $pace", sounds[0].reads, sounds[1].reads)
            assertEquals("$stamp, $pace: questions", sounds[0].device.reads, sounds[1].device.reads)
        }
    }

    /** A right count that is late for a while: Media3 comes back to it, and is left to. */
    @Test
    fun aRightCountThatIsLateIsGivenAsItIs() {
        val faults = mapOf(
            "0 for 600 ms" to SoundDevice.Fault(count = { ms, us -> if (ms < 600) 0 else us }),
            "held for 1.5 s" to SoundDevice.Fault(count = { ms, us -> if (ms in 2_000..3_500) 1_950_000 else us }),
            "in steps of 300 ms" to SoundDevice.Fault(count = { _, us -> us / 300_000 * 300_000 }),
        )
        val wrong = faults.flatMap { (what, fault) ->
            listOf(Stamp.NONE, Stamp.RIGHT).mapNotNull { stamp ->
                val (media3, ours) = listOf(false, true).map { Sound(ours = it, stamp = stamp, fault = fault).apply { jump(); fill() } }
                media3.output.play()
                ours.output.play()
                repeat(3_000) {
                    for (sound in listOf(media3, ours)) {
                        sound.fill()
                        sound.read()
                    }
                    ShadowSystemClock.advanceBy(Duration.ofMillis(10))
                }
                "$what, $stamp: ends ${ours.endsOffMs()} ms off, Media3 ${media3.endsOffMs()}".takeIf { ours.reads != media3.reads }
            }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    /** A pause while a right count is late: what it says then is no limit to what it says next. */
    @Test
    fun aPauseWhileARightCountIsLate() {
        val faults = mapOf(
            "held from 3 to 4.5 s, paused at 4.2 s" to (4_200L to SoundDevice.Fault(count = { ms, us -> if (ms in 3_000..4_500) 2_950_000 else us })),
            "0 for 1.5 s, paused at 1 s" to (1_000L to SoundDevice.Fault(count = { ms, us -> if (ms < 1_500) 0 else us })),
        )
        val wrong = faults.flatMap { (what, case) ->
            listOf(Stamp.NONE, Stamp.RIGHT).mapNotNull { stamp ->
                val (media3, ours) = listOf(false, true).map {
                    Sound(ours = it, stamp = stamp, fault = case.second).run {
                        jump()
                        fill()
                        output.play()
                        run(case.first)
                        output.pause()
                        run(100)
                        output.play()
                        run(30_000)
                        reads to endsOffMs()
                    }
                }
                // Media3 reads the real time too: a few microseconds from one run to the next.
                val isSame = ours.first.zip(media3.first).all { (a, b) -> abs(a.first - b.first) <= 100 }
                "$what, $stamp: ends ${ours.second} ms off, Media3 ${media3.second}".takeIf { !isSame }
            }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    /** The first sound comes little by little: the wrong count is only known for it once the clock has gone ahead with it. */
    @Test
    fun aCountFoundWrongLateLeavesNoLead() {
        val counts = mapOf<String, (Long, Long) -> Long>(
            "held" to { _, _ -> 60_000_000 },
            "going on from 500 ms" to { _, us -> us + 500_000 },
        )
        val wrong = counts.flatMap { (what, count) ->
            listOf(Stamp.NONE, Stamp.RIGHT).flatMap { stamp ->
                (1..8).mapNotNull { frames ->
                    val sound = Sound(ours = true, stamp = stamp, fault = SoundDevice.Fault(count = count)).apply {
                        jump()
                        output.play()
                        repeat(frames) {
                            fill(frames = 1)
                            run(10, fills = false)
                        }
                        run(10_000)
                    }
                    "$what, $stamp, $frames frames: ends ${sound.endsOffMs()} ms off".takeIf { sound.endsOffMs() > 100 }
                }
            }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    /** A count ahead for a while, late before: taken for wrong, then believed again, and nothing stays of it. */
    @Test
    fun aCountTakenForWrongByMistakeIsBelievedAgain() {
        for (stamp in listOf(Stamp.NONE, Stamp.RIGHT)) {
            val fault = SoundDevice.Fault(count = { ms, us -> if (ms < 600) 0 else maxOf(us, 1_400_000) })
            val sound = Sound(ours = true, stamp = stamp, fault = fault).apply { jump(); fill(); output.play(); run(30_000) }
            assertTrue("$stamp: ends ${sound.endsOffMs()} ms off", sound.endsOffMs() <= 60)
            // At the most a picture, and the time since the last read.
            assertTrue("$stamp: leaps", sound.reads.zipWithNext { a, b -> b.first - a.first }.drop(60).max() <= 55_000)
        }
    }

    /** A count that goes back a little: without timestamps, Media3 alone takes it for one that went all the way round, and the clock for what is written. */
    @Test
    fun aCountThatGoesBackALittle() {
        val fault = SoundDevice.Fault(count = { ms, us -> if (ms in 2_000..2_100) us - 50_000 else us })
        for (stamp in listOf(Stamp.NONE, Stamp.RIGHT)) {
            val (media3, ours) = listOf(false, true).map {
                Sound(ours = it, stamp = stamp, fault = fault).apply { jump(); fill(); output.play(); run(10_000) }.endsOffMs()
            }
            if (stamp == Stamp.NONE) assertTrue("Media3 ends $media3 ms off", media3 > 800)
            assertTrue("$stamp: ends $ours ms off", ours <= 60)
        }
    }

    /** The sound falls behind the time played on a device whose count is held: its timestamp tells. */
    @Test
    fun aSoundThatFallsBehindIsFollowed() {
        val faults = mapOf(
            "awake 1 s late" to SoundDevice.Fault(latencyMs = 1_000),
            "stopped for 2 s" to SoundDevice.Fault(silentMs = 3_000L..5_000L),
            "stopped for 2 s, twice" to SoundDevice.Fault(silentMs = 3_000L..5_000L, againMs = 20_000L..22_000L),
        )
        val wrong = faults.mapNotNull { (what, fault) ->
            val sound = Sound(ours = true, fault = fault).apply { jump(staleUs = 600_000_000); fill(); output.play(); run(40_000) }
            "$what: ends ${sound.endsOffMs()} ms off".takeIf { sound.endsOffMs() > 60 }
        }
        assertEquals(emptyList<String>(), wrong)
        for (fillsFirst in listOf(true, false)) {
            val sound = Sound(ours = true).apply { jump(staleUs = 600_000_000); fill(); output.play(); run(3_000) }
            // The playback thread does nothing: the output runs dry.
            ShadowSystemClock.advanceBy(Duration.ofSeconds(3))
            if (fillsFirst) sound.fill()
            sound.read()
            sound.run(20_000)
            assertTrue("the thread stalled, $fillsFirst: ends ${sound.endsOffMs()} ms off", sound.endsOffMs() <= 60)
        }
    }

    /** What watches over a player that is stuck looks at its clock. */
    @Test
    fun theClockOfASoundThatStopsStops() {
        for (stale in listOf(0L, 600_000_000L)) for (stamp in Stamp.entries) {
            val sound = Sound(ours = true, stamp = stamp, fault = SoundDevice.Fault(silentMs = 3_000L..Long.MAX_VALUE)).apply { jump(stale); fill(); output.play(); run(60_000) }
            val (given, heard) = sound.reads.last()
            assertTrue("$stale, $stamp: ${(given - heard) / 1_000} ms past the last sound", given - heard <= SoundDevice.ROOM_US)
            // Media3's own goes to and fro by a few frames.
            assertEquals("$stale, $stamp: still", given.toDouble(), sound.reads[sound.reads.size - 5_000].first.toDouble(), 50_000.0)
        }
    }

    @Test
    fun aPauseChangesNothing() {
        val sound = Sound(ours = true).apply { jump(staleUs = 60_000_000); fill(); output.play(); run(2_000) }
        sound.output.pause()
        val paused = sound.read()
        sound.run(180_000, stepMs = 1_000)
        assertEquals("still", paused, sound.read())
        sound.output.play()
        sound.run(5_000)
        sound.assertHolds("after a pause")
    }

    @Test
    fun twoQuickJumps() {
        val sound = Sound(ours = true)
        for ((stale, ms) in listOf(60_000_000L to 90L, 60_000_000L to 500L, 2_000_000L to 5_000L, 0L to 2_000L)) {
            sound.jump(stale)
            sound.reads.clear()
            sound.output.play()
            sound.run(ms)
            sound.assertHolds("$stale, $ms")
            sound.output.pause()
            sound.output.release()
        }
    }

    /** A count under what is written passes for a right one: Media3 goes to it by a tenth, which takes the clock no further than a tenth of it. */
    @Test
    fun aShortHeldCountTakesTheClockNowhere() {
        for (stamp in Stamp.entries) {
            val sound = Sound(ours = true, stamp = stamp).apply { jump(staleUs = 500_000); fill(); output.play(); run(5_000) }
            assertTrue("$stamp: ${sound.offMs()} ms", sound.offMs() <= 120)
        }
    }

    @Test
    fun theSpeedOfTheOutputCounts() {
        for (stamp in listOf(Stamp.NONE, Stamp.RIGHT)) {
            val sound = Sound(ours = true, stamp = stamp).apply { jump(staleUs = 60_000_000); fill(); output.play(); run(1_000) }
            sound.output.setPlaybackParameters(PlaybackParameters(1.5f))
            sound.run(5_000)
            sound.assertHolds("$stamp")
        }
    }

    /** Media3 alone ends the film with what the output holds still to be heard. */
    @Test
    fun theEndIsHeard() {
        val sound = Sound(ours = true).apply { jump(staleUs = 60_000_000); fill(); output.play(); run(3_000) }
        val endUs = sound.written * 32_000L
        sound.output.stop()
        sound.reads.clear()
        sound.run(2_000, fills = false)
        sound.assertHolds("the end")
        assertEquals(endUs, sound.reads.last().first)
    }

    @Test
    fun decodedSoundKeepsMedia3sOutput() {
        val given = Sound(ours = false).apply { jump() }.output
        val media3 = object : AudioOutputProvider by AudioTrackAudioOutputProvider.Builder(ApplicationProvider.getApplicationContext()).build() {
            override fun getAudioOutput(config: AudioOutputProvider.OutputConfig) = given
        }
        val ours = SoundClockProvider(media3) { DiagnosticsSink.None }
        assertSame(given, ours.getAudioOutput(config(C.ENCODING_PCM_16BIT)))
        assertSame("offload", given, ours.getAudioOutput(config(C.ENCODING_AC3).buildUpon().setIsOffload(true).build()))
        assertSame("tunneling", given, ours.getAudioOutput(config(C.ENCODING_AC3).buildUpon().setIsTunneling(true).build()))
    }

    @Test
    fun theDiagnosticsSayIt() {
        val told = Told()
        val sound = Sound(ours = true, told = told)
        fun play(staleUs: Long, ms: Long) = sound.apply { jump(staleUs); fill(); output.play(); run(ms); output.pause(); output.release() }
        play(0, 3_000)
        play(2_950_000, 20_000)
        play(60_000_000, 2_000)
        val jumps = told.of(DiagEvent.AUDIO_CLOCK)
        assertEquals(listOf(false, true, true), jumps.map { it["stale"] })
        assertTrue("${jumps[0]}", jumps[0]["leadMs"] as Long in -60..0 && jumps[0]["givenMs"] == jumps[0]["leadMs"])
        assertTrue("${jumps[1]}", jumps[1]["leadMs"] as Long > 700 && jumps[1]["countMs"] == 2_950L && jumps[1]["beforeMs"] as Long in 2_940..2_960 && jumps[1]["givenMs"] as Long in -100..0)
        assertNotNull(jumps[1]["timestampMs"])
        val stale = told.of(DiagEvent.AUDIO_STALE_COUNT)
        assertEquals(listOf("RIGHT", "LEFT"), stale.map { (it["until"] as Word).text })
        assertEquals(listOf("TIMESTAMP", "TIMESTAMP"), stale.map { (it["did"] as Word).text })
        assertTrue("${stale[0]}", stale[0]["lastedMs"] as Long in 2_000..14_000 && stale[0]["leadMs"] as Long > 800)
        assertTrue("${stale[1]}", stale[1]["lastedMs"] as Long in 1_950..2_000)
    }

    @Test
    fun theDiagnosticsCostNothingWhenOff() {
        val told = Told(on = false)
        Sound(ours = true, told = told).apply { jump(staleUs = 60_000_000); fill(); output.play(); run(3_000); output.release() }
        assertEquals(emptyList<Any>(), told.events)
    }
}

/** A jump on a device whose count is stale, for the test of what the diagnostics send. */
@OptIn(UnstableApi::class)
internal fun tellStaleCount(sink: DiagnosticsSink) {
    val track = AudioTrack.Builder().setAudioFormat(AudioFormat.Builder().setSampleRate(48_000).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build()).build()
    val amplifier = object : AudioOutputProvider by AudioTrackAudioOutputProvider.Builder(ApplicationProvider.getApplicationContext()).build() {
        override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput = object : ForwardingAudioOutput(AudioTrackAudioOutput(track, config, null, Clock.DEFAULT)) {
            override fun getPositionUs() = 5_000_000L
        }
    }
    val config = AudioOutputProvider.OutputConfig.Builder().setEncoding(C.ENCODING_AC3).setSampleRate(48_000).setChannelMask(12).setBufferSize(64_000).build()
    val output = SoundClockProvider(amplifier) { sink }.getAudioOutput(config)
    output.play()
    output.positionUs
    ShadowSystemClock.advanceBy(Duration.ofMillis(1_100))
    output.positionUs
    output.release()
}
