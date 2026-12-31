package com.markedoe.ondo.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ForwardingExtractor
import androidx.media3.extractor.ForwardingExtractorOutput
import androidx.media3.extractor.ForwardingExtractorsFactory
import androidx.media3.extractor.ForwardingTrackOutput
import androidx.media3.extractor.TrackOutput
import kotlin.math.abs

/**
 * A film's exact rate, for the screen to follow it ([FrameRateMatching.modeFor]): one of the rates films are made at, or
 * nothing. What the stream says is often missing (MKV) or rounded (24 for 23.976): the times of its pictures tell.
 */
object FilmRate {
    private val RATES = listOf(24_000 / 1001.0, 24.0, 25.0, 30_000 / 1001.0, 30.0, 48_000 / 1001.0, 48.0, 50.0, 60_000 / 1001.0, 60.0)

    /** Less than half of what separates 23.976 from 24. */
    private const val CLOSE = 0.0004

    /** The rate films are made at that [rate] is, 23.98 being 23.976; null when it is none. */
    fun standard(rate: Double): Double? = RATES.firstOrNull { abs(rate / it - 1) <= CLOSE }

    /** [rate], as a stream says it, may be another one rounded: 24, 30, 48 and 60 have a neighbour a thousandth below. */
    fun mayBeRounded(rate: Double): Boolean = rate in listOf(24.0, 30.0, 48.0, 60.0)
}

/**
 * The rate of a film from the times of its pictures, in the order they are stored. [MIN_SPAN_US] of them are needed: times
 * kept to the millisecond (MKV) then tell 23.976 from 24. Pictures that do not follow each other evenly give no rate.
 */
class PictureTimes {
    sealed interface Answer {
        data object Waiting : Answer

        /** [rate]: one of [FilmRate]'s; null when the pictures tell none. */
        data class Known(val rate: Double?) : Answer
    }

    private val times = ArrayList<Long>()
    private var next = FIRST_LOOK

    /** The stream goes on from elsewhere (a seek): the times start again. */
    fun restart() {
        times.clear()
        next = FIRST_LOOK
    }

    fun add(timeUs: Long): Answer {
        times += timeUs
        if (times.size < next) return Answer.Waiting
        next += STEP
        val sorted = times.sorted()
        if (sorted[sorted.size - 1 - REORDERED] - sorted[0] < MIN_SPAN_US) return if (times.size >= MOST) Answer.Known(null) else Answer.Waiting
        // The last ones may still miss a picture stored after one it is shown before.
        val shown = sorted.subList(0, sorted.size - REORDERED)
        val length = (shown.last() - shown.first()).toDouble() / (shown.size - 1)
        val even = (1 until shown.size).all { abs(shown[it] - shown[it - 1] - length) <= UNEVEN_US }
        return Answer.Known(if (even) FilmRate.standard(1_000_000 / length) else null)
    }

    private companion object {
        const val MIN_SPAN_US = 3_200_000L
        const val FIRST_LOOK = 90
        const val STEP = 12
        const val REORDERED = 16
        const val MOST = 1_000

        /** Times kept to the millisecond are off by one at most. */
        const val UNEVEN_US = 1_500.0
    }
}

/**
 * Media3's extractors, listened to: the times of the pictures are read as the film loads, seconds before they show, so
 * that the screen is asked for its mode as early as can be. Answers once, on a loading thread; a film in pieces (HLS,
 * DASH) is not read here, and says its rate in its playlist.
 */
@OptIn(UnstableApi::class)
class PictureTimesReader(factory: ExtractorsFactory = DefaultExtractorsFactory(), private val onRate: (Double?) -> Unit) :
    ForwardingExtractorsFactory(factory) {
    /** Pictures were read here: their times will tell the rate, or that there is none. */
    @Volatile
    var reads = false
        private set

    private val times = PictureTimes()
    private var answered = false

    override fun createExtractors(): Array<Extractor> = listened(super.createExtractors())

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> = listened(super.createExtractors(uri, responseHeaders))

    private fun listened(extractors: Array<Extractor>): Array<Extractor> = Array(extractors.size) { Listened(extractors[it]) }

    @Synchronized
    private fun restart() = times.restart()

    @Synchronized
    private fun picture(timeUs: Long) {
        if (answered) return
        reads = true
        val answer = times.add(timeUs) as? PictureTimes.Answer.Known ?: return
        answered = true
        onRate(answer.rate)
    }

    private inner class Listened(extractor: Extractor) : ForwardingExtractor(extractor) {
        override fun init(output: ExtractorOutput) {
            restart()
            super.init(Output(output))
        }

        override fun seek(position: Long, timeUs: Long) {
            restart()
            super.seek(position, timeUs)
        }
    }

    private inner class Output(output: ExtractorOutput) : ForwardingExtractorOutput(output) {
        private var video: TrackOutput? = null

        /** The first picture track only: a cover or a second angle has its own times. */
        override fun track(id: Int, type: Int): TrackOutput {
            val track = super.track(id, type)
            if (type != C.TRACK_TYPE_VIDEO || (video != null && video !== track)) return track
            video = track
            return Pictures(track)
        }
    }

    private inner class Pictures(track: TrackOutput) : ForwardingTrackOutput(track) {
        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
            super.sampleMetadata(timeUs, flags, size, offset, cryptoData)
            picture(timeUs)
        }
    }
}
