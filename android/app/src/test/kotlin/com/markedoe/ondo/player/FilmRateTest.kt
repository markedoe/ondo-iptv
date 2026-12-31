package com.markedoe.ondo.player

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.markedoe.ondo.HangGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** A film's rate, from what its stream says or from the times of its pictures: the right one or none. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class FilmRateTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private val rates = listOf(24_000 / 1001.0, 24.0, 25.0, 30_000 / 1001.0, 30.0, 48.0, 50.0, 60_000 / 1001.0, 60.0)

    @Test
    fun aRateSaidByTheStreamIsOneFilmsAreMadeAtOrNone() {
        for (rate in rates) assertEquals(rate, FilmRate.standard(rate)!!, 0.0)
        assertEquals(24_000 / 1001.0, FilmRate.standard(23.98)!!, 0.0)
        assertEquals(24_000 / 1001.0, FilmRate.standard(23.976f.toDouble())!!, 0.0)
        assertEquals(30_000 / 1001.0, FilmRate.standard(29.97)!!, 0.0)
        for (rate in listOf(-1.0, 0.0, 12.0, 15.0, 23.0, 23.99, 26.0, 1_000.0)) assertNull("$rate", FilmRate.standard(rate))
        assertTrue(FilmRate.mayBeRounded(24.0))
        assertFalse(FilmRate.mayBeRounded(25.0))
        assertFalse(FilmRate.mayBeRounded(24_000 / 1001.0))
    }

    /** The times of a film's pictures in the order they are stored (each fourth one before the three it helps to build), to the millisecond as MKV keeps them. */
    private fun stored(rate: Double, count: Int = 400, from: Long = 0): List<Long> =
        (0 until count).chunked(4).flatMap { listOf(it.last()) + it.dropLast(1) }.map { from + Math.round(it * 1_000 / rate) * 1_000 }

    /** The answer, and after how many pictures. */
    private fun answer(times: List<Long>, reader: PictureTimes = PictureTimes()): Pair<PictureTimes.Answer.Known, Int>? {
        times.forEachIndexed { index, time -> (reader.add(time) as? PictureTimes.Answer.Known)?.let { return it to index + 1 } }
        return null
    }

    @Test
    fun thePicturesTimesTellEachRateApart() {
        for (rate in rates) for (from in listOf(0L, 41_000L, 3_600_017_000L)) {
            val (known, pictures) = answer(stored(rate, from = from))!!
            assertEquals("$rate from $from", rate, known.rate!!, 0.0)
            assertTrue("$rate: known within 5 s of film ($pictures pictures)", pictures / rate < 5)
        }
    }

    @Test
    fun picturesThatDoNotFollowEvenlyTellNoRate() {
        val film = stored(24.0)
        assertNull("a picture missing", answer(film.filterIndexed { index, _ -> index != 41 })!!.first.rate)
        assertNull("no rate films are made at", answer(stored(21.0))!!.first.rate)
        assertNull("two rates in turn", answer((0 until 200).map { it / 2 * 75_000L + it % 2 * 33_000L })!!.first.rate)
        assertNull("times that stand still", answer(List(2_000) { 40_000L })!!.first.rate)
        assertNull("too short to tell", answer(film.take(60)))
    }

    @Test
    fun aSeekStartsTheTimesAgain() {
        val reader = PictureTimes()
        for (time in stored(24.0).take(50)) assertEquals(PictureTimes.Answer.Waiting, reader.add(time))
        reader.restart()
        assertEquals(24.0, answer(stored(24.0, from = 1_800_000_000), reader)!!.first.rate!!, 0.0)
    }

    private class Track : TrackOutput {
        val times = ArrayList<Long>()
        override fun format(format: Format) = Unit
        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int) = length
        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) = Unit
        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) { times += timeUs }
    }

    /** Media3's place in the player: every track the extractor asks for. */
    private class Tracks : ExtractorOutput {
        val made = LinkedHashMap<Int, Track>()
        override fun track(id: Int, type: Int): TrackOutput = made.getOrPut(id) { Track() }
        override fun endTracks() = Unit
        override fun seekMap(seekMap: SeekMap) = Unit
    }

    private class Container : Extractor {
        lateinit var output: ExtractorOutput
        override fun sniff(input: ExtractorInput) = true
        override fun init(output: ExtractorOutput) { this.output = output }
        override fun read(input: ExtractorInput, seekPosition: PositionHolder) = Extractor.RESULT_END_OF_INPUT
        override fun seek(position: Long, timeUs: Long) = Unit
        override fun release() = Unit
    }

    @Test
    fun theFirstPictureTrackIsReadAsItLoadsAndEverythingGoesOnToThePlayer() {
        val container = Container()
        val answers = ArrayList<Pair<Double?, String>>()
        val reader = PictureTimesReader(ExtractorsFactory { arrayOf(container) }) { rate, source -> answers += rate to source }
        val tracks = Tracks()
        reader.createExtractors().single().init(tracks)
        val sound = container.output.track(1, C.TRACK_TYPE_AUDIO)
        assertFalse("no pictures here", reader.reads)
        val film = container.output.track(2, C.TRACK_TYPE_VIDEO)
        assertTrue("the player may know the format before the first picture", reader.reads)
        val cover = container.output.track(3, C.TRACK_TYPE_VIDEO)
        repeat(200) { sound.sampleMetadata(it * 32_000L, C.BUFFER_FLAG_KEY_FRAME, 10, 0, null) }
        repeat(200) { cover.sampleMetadata(it * 40_000L, C.BUFFER_FLAG_KEY_FRAME, 10, 0, null) }
        val times = stored(24_000 / 1001.0)
        for (time in times) film.sampleMetadata(time, 0, 10, 0, null)
        assertEquals("once", listOf<Pair<Double?, String>>(24_000 / 1001.0 to "pictures"), answers)
        assertEquals(times, tracks.made.getValue(2).times)
        assertEquals(200, tracks.made.getValue(1).times.size)
        assertEquals(200, tracks.made.getValue(3).times.size)
    }

    /** What the reader answers for a stream that says [said] and holds pictures at [times]. */
    private fun answers(said: Float, times: List<Long>): List<Pair<Double?, String>> {
        val container = Container()
        val answers = ArrayList<Pair<Double?, String>>()
        PictureTimesReader(ExtractorsFactory { arrayOf(container) }) { rate, source -> answers += rate to source }.createExtractors().single().init(Tracks())
        val film = container.output.track(1, C.TRACK_TYPE_VIDEO)
        film.format(Format.Builder().setSampleMimeType("video/avc").setFrameRate(said).build())
        for (time in times) film.sampleMetadata(time, 0, 10, 0, null)
        return answers
    }

    /** A picture missing here and there: the figure of the stream is the best there is. */
    @Test
    fun unevenPicturesLeaveTheRateTheStreamSays() {
        val uneven = stored(24.0).filterIndexed { index, _ -> index % 41 != 7 }
        for (said in listOf(24.0, 30.0, 48.0, 60.0)) assertEquals("$said", listOf<Pair<Double?, String>>(said to "stream"), answers(said.toFloat(), uneven))
        assertEquals("nothing said", listOf<Pair<Double?, String>>(null to "pictures"), answers(-1f, uneven))
        assertEquals("even pictures know better", listOf<Pair<Double?, String>>(24_000 / 1001.0 to "pictures"), answers(24f, stored(24_000 / 1001.0)))
        assertEquals("even, at no rate of a film", listOf<Pair<Double?, String>>(null to "pictures"), answers(24f, stored(21.0)))
    }

    /** Another source of the film: its own rate is told, whatever the one before still loads. */
    @Test
    fun anotherSourceIsReadAgain() {
        val containers = ArrayDeque(listOf(Container(), Container()))
        val (first, second) = containers.toList()
        val answers = ArrayList<Double?>()
        val reader = PictureTimesReader(ExtractorsFactory { arrayOf(containers.removeFirst()) }) { rate, _ -> answers += rate }
        reader.createExtractors().single().init(Tracks())
        val before = first.output.track(1, C.TRACK_TYPE_VIDEO)
        for (time in stored(24_000 / 1001.0)) before.sampleMetadata(time, 0, 10, 0, null)
        reader.again()
        assertFalse(reader.reads)
        reader.createExtractors().single().init(Tracks())
        val after = second.output.track(1, C.TRACK_TYPE_VIDEO)
        stored(24_000 / 1001.0, from = 60_000_000).zip(stored(25.0)).forEach { (old, new) ->
            before.sampleMetadata(old, 0, 10, 0, null)
            after.sampleMetadata(new, 0, 10, 0, null)
        }
        assertEquals(listOf<Double?>(24_000 / 1001.0, 25.0), answers)
    }

    @Test
    fun aRateAlreadyKnownIsNotReadUntilAnotherSourceOpens() {
        val container = Container()
        val answers = ArrayList<Double?>()
        val reader = PictureTimesReader(ExtractorsFactory { arrayOf(container) }, answered = true) { rate, _ -> answers += rate }
        for (expected in listOf(emptyList(), listOf<Double?>(25.0))) {
            reader.createExtractors().single().init(Tracks())
            val film = container.output.track(1, C.TRACK_TYPE_VIDEO)
            for (time in stored(25.0)) film.sampleMetadata(time, 0, 10, 0, null)
            assertEquals(expected, answers)
            reader.again()
        }
    }
}
