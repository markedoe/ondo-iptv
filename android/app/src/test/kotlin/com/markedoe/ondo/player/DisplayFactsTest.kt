package com.markedoe.ondo.player

import android.media.MediaCodecInfo
import android.view.Display
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.core.library.DefaultReason
import com.markedoe.ondo.core.library.FilmVersions
import com.markedoe.ondo.core.library.PictureSupport
import com.markedoe.ondo.core.library.ScreenNote
import com.markedoe.ondo.core.model.Movie
import com.markedoe.ondo.core.model.PictureRange
import com.markedoe.ondo.core.model.StreamSpecs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * What the app reads of a screen, with fake displays: its largest mode (not the mode of the moment, nor the size the
 * interface is drawn at), the HDR formats it reports, the decoders; and the version of a film that plays first on it.
 * Invented names only.
 */
class DisplayFactsTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private val hdr10 = Display.HdrCapabilities.HDR_TYPE_HDR10
    private val hdr10Plus = Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS
    private val hlg = Display.HdrCapabilities.HDR_TYPE_HLG
    private val dolbyVision = Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION

    /** A 4K TV with HDR10, HDR10+ and HLG and no Dolby Vision, behind a box whose mode reads 1080p, with a DV decoder. */
    private val samsung4k = DisplayFacts.of(
        current = 1920 to 1080,
        modes = listOf(1920 to 1080, 1280 to 720, 3840 to 2160, 4096 to 2160),
        hdrTypes = listOf(hdr10, hdr10Plus, hlg),
        dolbyVisionDecoder = true,
        hevcMain10Decoder = true,
    )

    /** A 1080p screen without HDR. */
    private val hd = DisplayFacts.of(current = 1920 to 1080, modes = listOf(1920 to 1080, 1280 to 720), hdrTypes = emptyList(), dolbyVisionDecoder = false, hevcMain10Decoder = true)

    /** A 4K screen with Dolby Vision, HDR10 and HLG, and a decoder for it. */
    private val dolbyVision4k = DisplayFacts.of(current = 3840 to 2160, modes = listOf(3840 to 2160), hdrTypes = listOf(dolbyVision, hdr10, hlg), dolbyVisionDecoder = true)

    @Test
    fun theLargestModeMakesA4kScreenWhateverTheModeOfTheMoment() {
        assertEquals(1920, samsung4k.currentWidth)
        assertEquals(4096 to 2160, samsung4k.largestWidth to samsung4k.largestHeight)
        assertEquals(PictureSupport(hdr = true, dolbyVision = false, uhd = true), samsung4k.pictureSupport())
        assertTrue(samsung4k.hdr10 && samsung4k.hdr10Plus && samsung4k.hlg)
        assertFalse("a box's decoder does not make the screen show Dolby Vision", samsung4k.dolbyVisionDisplay)

        assertEquals(PictureSupport(hdr = false, dolbyVision = false, uhd = false), hd.pictureSupport())
        assertEquals(PictureSupport(hdr = true, dolbyVision = true, uhd = true), dolbyVision4k.pictureSupport())
        // A 4K projector without HDR whose menus are drawn in 1080p: 4K by its modes.
        val projector = DisplayFacts.of(current = 1920 to 1080, modes = listOf(1920 to 1080, 3840 to 2160), hdrTypes = emptyList())
        assertEquals(PictureSupport(hdr = false, dolbyVision = false, uhd = true), projector.pictureSupport())
        // A screen that says Dolby Vision without a decoder for it.
        assertFalse(dolbyVision4k.copy(dolbyVisionDecoder = false).pictureSupport().dolbyVision)
        // The decoders not read yet: the display's word.
        assertTrue(dolbyVision4k.copy(dolbyVisionDecoder = null).pictureSupport().dolbyVision)
        // A box that reports no mode list: the mode of the moment.
        assertTrue(DisplayFacts.of(current = 3840 to 2160, modes = emptyList(), hdrTypes = emptyList()).pictureSupport().uhd)
    }

    /**
     * A box in "auto" whose display lists its 1080p interface mode only, on a 4K HDR10/HLG TV without Dolby Vision: the
     * `display-size` property Media3 reads says 3840x2160, so it is a 4K screen (it read "chosen for: HDR" before).
     */
    @Test
    fun aBoxListingIts1080pModeOnlyIs4kByItsDisplaySize() {
        val box = DisplayFacts.of(current = 1920 to 1080, modes = listOf(1920 to 1080), hdrTypes = listOf(hdr10, hlg), dolbyVisionDecoder = false, hevcMain10Decoder = true)
        assertFalse("the modes alone say 1080p", box.pictureSupport().uhd)
        val read = box.with(DisplayFacts.Screen(displaySize = 3840 to 2160, television = true))
            .with(DisplayFacts.Decoders(dolbyVisionDecoder = false, hevcMain10Decoder = true, uhdDecoder = false))
        assertEquals(DisplayFacts.UhdSource.DISPLAY_SIZE, read.uhdSource)
        assertEquals(PictureSupport(hdr = true, dolbyVision = false, uhd = true), read.pictureSupport())
        assertEquals(1920 to 1920, read.currentWidth to read.largestWidth)
    }

    /**
     * No `display-size` property (Media3 then gives back the mode, 1080p) on a box listing one size: a TV whose display
     * takes HDR with a hardware decoder for 3840×2160 is 4K; a phone, a software decoder or an SDR screen is not; a plain
     * 1080p screen is not.
     */
    @Test
    fun withoutTheDisplaySizeAnHdrTvWithA4kHardwareDecoderIs4k() {
        val box = DisplayFacts.of(current = 1920 to 1080, modes = listOf(1920 to 1080), hdrTypes = listOf(hdr10, hdr10Plus, hlg))
        fun facts(television: Boolean, uhdDecoder: Boolean, of: DisplayFacts = box, size: Pair<Int, Int> = 1920 to 1080) =
            of.with(DisplayFacts.Screen(displaySize = size, television = television))
                .with(DisplayFacts.Decoders(dolbyVisionDecoder = true, hevcMain10Decoder = true, uhdDecoder = uhdDecoder))
        assertEquals(DisplayFacts.UhdSource.HDR_AND_DECODER, facts(television = true, uhdDecoder = true).uhdSource)
        assertTrue(facts(television = true, uhdDecoder = true).pictureSupport().uhd)
        assertTrue("no display size at all", facts(television = true, uhdDecoder = true, size = 0 to 0).pictureSupport().uhd)
        assertFalse("a phone with a 4K decoder", facts(television = false, uhdDecoder = true).pictureSupport().uhd)
        assertFalse("no 4K hardware decoder", facts(television = true, uhdDecoder = false).pictureSupport().uhd)
        assertFalse("an SDR TV", facts(television = true, uhdDecoder = true, of = hd).pictureSupport().uhd)
        // Not read before the decoders, where only they can say.
        assertFalse(box.with(DisplayFacts.Screen(displaySize = 1920 to 1080, television = true)).uhdChecked)
        // The plain 1080p case: nothing says 4K, and once read it is a "no", not "unknown".
        val plain = facts(television = true, uhdDecoder = false, of = hd)
        assertEquals(null, plain.uhdSource)
        assertTrue(plain.uhdChecked)
        assertFalse(hd.uhdChecked)
        // The modes first, whatever the rest says.
        assertEquals(DisplayFacts.UhdSource.MODES, samsung4k.uhdSource)

        // Only a hardware HEVC or Dolby Vision decoder for 3840×2160 counts.
        val hevc = DisplayFacts.HEVC_MIME
        assertTrue(DisplayFacts.decoderFacts(listOf(DisplayFacts.Decoder(mapOf(hevc to emptyList()), hardware = true, uhdTypes = setOf(hevc)))).third)
        assertFalse(DisplayFacts.decoderFacts(listOf(DisplayFacts.Decoder(mapOf(hevc to emptyList()), hardware = false, uhdTypes = setOf(hevc)))).third)
        assertFalse(DisplayFacts.decoderFacts(listOf(DisplayFacts.Decoder(mapOf("video/avc" to emptyList()), hardware = true, uhdTypes = setOf("video/avc")))).third)
        assertFalse(DisplayFacts.hardware("c2.android.hevc.decoder", hardwareAccelerated = null))
        assertFalse(DisplayFacts.hardware("OMX.google.hevc.decoder", hardwareAccelerated = null))
        assertTrue(DisplayFacts.hardware("OMX.amlogic.hevc.decoder.awesome2", hardwareAccelerated = null))
        assertFalse(DisplayFacts.hardware("OMX.amlogic.hevc.decoder.awesome2", hardwareAccelerated = false))
    }

    /**
     * 1080p HDR screens whose decoder still takes 2160p are no 4K: a stick (or an FHD HDR TV) listing several sizes, and
     * a display whose size Media3 read below 4K (not the mode of the moment's).
     */
    @Test
    fun a1080pHdrStickWithA4kDecoderIsNo4k() {
        val decoders = DisplayFacts.Decoders(dolbyVisionDecoder = false, hevcMain10Decoder = true, uhdDecoder = true)
        val stick = DisplayFacts.of(current = 1920 to 1080, modes = listOf(1920 to 1080, 1280 to 720, 720 to 576), hdrTypes = listOf(hdr10, hlg))
            .with(DisplayFacts.Screen(displaySize = 1920 to 1080, television = true)).with(decoders)
        assertEquals(null, stick.uhdSource)
        assertTrue(stick.uhdChecked)
        // One size listed (720p), a display size of 1080p read: no 4K.
        val read = DisplayFacts.of(current = 1280 to 720, modes = listOf(1280 to 720), hdrTypes = listOf(hdr10))
            .with(DisplayFacts.Screen(displaySize = 1920 to 1080, television = true)).with(decoders)
        assertTrue(read.displaySizeRead)
        assertEquals(null, read.uhdSource)
    }

    /**
     * A box that lists 1080p modes only, at every rate, no 4K one and no HDR type, though its decoder takes 4K and Dolby
     * Vision: no 4K screen. In the viewer's language the plain 1080p version plays, neither the 4K Dolby Vision nor the 720p.
     */
    @Test
    fun aScreenThatReports1080pModesOnlyPlaysThePlain1080pVersion() {
        val screen = DisplayFacts.of(current = 1920 to 1080, modes = List(5) { 1920 to 1080 }, hdrTypes = emptyList())
            .with(DisplayFacts.Screen(displaySize = 1920 to 1080, television = true))
            .with(DisplayFacts.Decoders(dolbyVisionDecoder = true, hevcMain10Decoder = true, uhdDecoder = true))
        assertEquals(null, screen.uhdSource)
        assertTrue(screen.uhdChecked)
        assertEquals(PictureSupport(hdr = false, dolbyVision = false, uhd = false), screen.pictureSupport())
        val german = movie("de", "DE - Sand Harbor 720p")
        val small = movie("small", "FR - Sand Harbor 720p")
        val dolby = movie("dolby", "FR - Sand Harbor 4K DV")
        val full = movie("full", "FR - Sand Harbor 1080p")
        val unlabelled = movie("plain", "FR - Sand Harbor")
        val german1080 = movie("de-full", "DE - Sand Harbor 1080p")
        fun plays(vararg versions: Movie) =
            FilmVersions.defaultVersion(versions.toList(), null, emptyList(), screen.pictureSupport(), { null }, com.markedoe.ondo.core.library.ViewerLanguage("fr"))
        for (order in listOf(listOf(german, small, dolby, full), listOf(dolby, full, small, german1080), listOf(full, dolby, german, small))) {
            assertEquals(full, plays(*order.toTypedArray()))
        }
        assertEquals("one that says no resolution", unlabelled, plays(german1080, dolby, small, unlabelled))
    }

    /**
     * The output's channels: an HDMI output whose plug says 8 is 7.1, though Media3's speaker layout reads stereo there;
     * the most of the layouts in whatever order; never Media3's default of 10.
     */
    @Test
    fun theSoundOutputsChannels() {
        val stereo = android.media.AudioFormat.CHANNEL_OUT_STEREO
        val surround = android.media.AudioFormat.CHANNEL_OUT_5POINT1
        assertEquals("7.1", com.markedoe.ondo.core.model.StreamSpecs.layout(AudioOutput.channels(listOf(stereo), maxChannelCount = 8, hdmi = true)))
        assertEquals(6, AudioOutput.channels(listOf(stereo, surround), maxChannelCount = 10, hdmi = false))
        assertEquals(6, AudioOutput.channels(listOf(surround, stereo), maxChannelCount = 10, hdmi = true))
        assertEquals(2, AudioOutput.channels(listOf(stereo), maxChannelCount = 10, hdmi = true))
        assertEquals(2, AudioOutput.channels(emptyList(), maxChannelCount = 0, hdmi = false))
        assertEquals(8, AudioOutput.channels(listOf(stereo), maxChannelCount = 8, hdmi = false))
    }

    /** What the sound output takes as it is, named in a set order, and its channels. */
    @Test
    fun theSoundOutputNamesWhatItTakesAsItIs() {
        val taken = setOf(androidx.media3.common.C.ENCODING_E_AC3_JOC, androidx.media3.common.C.ENCODING_AC3, androidx.media3.common.C.ENCODING_E_AC3)
        assertEquals(AudioOutput(listOf("AC-3", "E-AC-3", "Atmos (E-AC-3 JOC)"), 8), AudioOutput.of({ it in taken }, 8))
        assertEquals(AudioOutput(emptyList(), 2), AudioOutput.of({ false }, 2))
        // Kept from the first reading when a later one has none.
        val output = AudioOutput(listOf("AC-3"), 6)
        val read = DisplayFacts(audioOutput = output).with(DisplayFacts.Screen(0 to 0, true, audioOutput = null))
        assertEquals(output, read.audioOutput)
    }

    @Test
    fun theDecodersAreReadFromTheirTypesAndProfiles() {
        val main10 = MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10
        val main = MediaCodecInfo.CodecProfileLevel.HEVCProfileMain
        assertEquals(true to true, DisplayFacts.decoders(listOf(mapOf("video/avc" to listOf(1)), mapOf("video/dolby-vision" to listOf(256)), mapOf("video/hevc" to listOf(main, main10)))))
        assertEquals(false to false, DisplayFacts.decoders(listOf(mapOf("video/hevc" to listOf(main)))))
    }

    private fun movie(id: String, name: String) = Movie(id = id, name = name, categoryId = "c", streamUrl = "http://stream.example.com/$id.mkv", year = 2026)

    private val plain = movie("x1", "|FR| Quartz Garden")
    private val dv = movie("x2", "|FR-4K DV| Quartz Garden")
    private val uhd = movie("x3", "|FR| Quartz Garden 4K")
    private val names: (String) -> String? = { null }

    private fun first(versions: List<Movie>, facts: DisplayFacts, specs: Map<String, StreamSpecs> = emptyMap()) =
        FilmVersions.defaultChoice(versions, null, emptyList(), facts.pictureSupport(), names) { specs[it] }

    private fun notes(movie: Movie, facts: DisplayFacts, specs: StreamSpecs? = null) =
        FilmVersions.screenNotes(FilmVersions.tags(movie.name, null), facts.pictureSupport(), specs)

    private fun dolbyVision(profile: Int?, compatibility: Int? = null) = StreamSpecs(
        width = 3840, height = 2160, range = PictureRange.DOLBY_VISION, videoCodec = "HEVC", dolbyVisionProfile = profile, dolbyVisionCompatibility = compatibility,
    )

    /** A 4K screen with HDR10 and no Dolby Vision: 4K first; Dolby Vision first only when its base layer shows right. */
    @Test
    fun a4kHdr10ScreenWithoutDolbyVision() {
        // A name saying "DV" only: profile unknown, not first; a 4K version without Dolby Vision is.
        assertEquals(plain to DefaultReason.BEST_FOR_SCREEN, first(listOf(plain, dv), samsung4k))
        assertEquals(listOf(ScreenNote.DOLBY_VISION_UNKNOWN), notes(dv, samsung4k))
        assertEquals(uhd to DefaultReason.BEST_FOR_SCREEN, first(listOf(plain, dv, uhd), samsung4k))
        // Profile 8.1: its HDR10 base layer plays.
        assertEquals(dv, first(listOf(plain, dv), samsung4k, mapOf(dv.id to dolbyVision(8, 1)))?.first)
        assertEquals(listOf(ScreenNote.DOLBY_VISION_BASE_LAYER), notes(dv, samsung4k, dolbyVision(8, 1)))
        // Profile 5: wrong colours, never first, even with a decoder on the box.
        assertEquals(plain, first(listOf(plain, dv), samsung4k, mapOf(dv.id to dolbyVision(5, 0)))?.first)
        assertEquals(listOf(ScreenNote.DOLBY_VISION_WRONG_COLOURS), notes(dv, samsung4k, dolbyVision(5, 0)))
        // A plain version measured in 1080p stays below a 4K one.
        val measured = mapOf(plain.id to StreamSpecs(width = 1920, height = 1080), uhd.id to StreamSpecs(width = 3840, height = 2160, range = PictureRange.HDR10))
        assertEquals(uhd, first(listOf(plain, uhd), samsung4k, measured)?.first)
        assertEquals(emptyList<ScreenNote>(), notes(uhd, samsung4k, measured[uhd.id]))
    }

    /** A 1080p screen without HDR: the plain version; the others say why. */
    @Test
    fun a1080pScreenWithoutHdr() {
        assertEquals(plain, first(listOf(plain, dv), hd)?.first)
        assertEquals(listOf(ScreenNote.DOLBY_VISION_UNKNOWN, ScreenNote.UHD_UNSUPPORTED), notes(dv, hd))
        assertEquals(plain, first(listOf(plain, dv), hd, mapOf(dv.id to dolbyVision(8, 1)))?.first)
        assertEquals(
            listOf(ScreenNote.DOLBY_VISION_BASE_LAYER, ScreenNote.UHD_UNSUPPORTED),
            notes(dv, hd, dolbyVision(8, 1)),
        )
        assertEquals(listOf(ScreenNote.HDR_UNSUPPORTED, ScreenNote.UHD_UNSUPPORTED), notes(uhd, hd, StreamSpecs(width = 3840, height = 2160, range = PictureRange.HDR10)))
    }

    /** A 4K screen with Dolby Vision: the Dolby Vision version, whatever its profile. */
    @Test
    fun a4kDolbyVisionScreen() {
        assertEquals(dv, first(listOf(plain, dv, uhd), dolbyVision4k)?.first)
        assertEquals(dv, first(listOf(plain, dv, uhd), dolbyVision4k, mapOf(dv.id to dolbyVision(5, 0)))?.first)
        assertEquals(emptyList<ScreenNote>(), notes(dv, dolbyVision4k, dolbyVision(5, 0)))
    }
}
