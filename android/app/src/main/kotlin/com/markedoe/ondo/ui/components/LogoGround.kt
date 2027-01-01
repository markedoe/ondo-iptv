package com.markedoe.ondo.ui.components

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.ui.graphics.Color
import coil3.size.Size
import coil3.transform.Transformation

/** The light ground behind a logo that would be lost on Ondo's dark ones. */
internal val LightLogoGround = Color(0xFFE4E4E8)

/**
 * Whether a channel's logo needs a light ground: one with a transparent ground of its own, drawn mostly in black or
 * other dark colours. Decided once per logo, on a few hundred of its pixels, as it is decoded (in the background, before
 * it shows), and kept by address: a row that comes back on screen looks it up, nothing more.
 */
internal object LogoGrounds {
    /** More than the logos the pictures' own memory cache holds: a logo still there always has its answer here. */
    private val light = LruCache<String, Boolean>(4_096)

    fun isLight(url: String): Boolean = light.get(url) == true

    fun keep(url: String, needsLight: Boolean) {
        light.put(url, needsLight)
    }

    /** Pixels looked at along each side, at most. */
    private const val SAMPLES = 24

    /** Below this light (0 to 1, as the eye sees it), a colour is hardly told from the dark grounds. */
    private const val DARK = 0.1f

    /** Above this one, it is hardly told from the light ground. */
    private const val BRIGHT = 0.5f

    fun needsLight(logo: Bitmap): Boolean {
        val tally = tally(logo)
        // A picture with a ground of its own (hardly a hole in it) shows as it was made.
        if (tally.drawn == 0 || tally.hasItsOwnGround) return false
        // Its white parts would be lost in turn on the light ground: they already show on the dark one.
        return tally.isDark
    }

    /** What [tally] counts on a logo's sampled pixels; the transparent ones are only [seen]. */
    internal class Tally(val seen: Int, val drawn: Int, val dark: Int, val bright: Int, val coloured: Int) {
        val hasItsOwnGround: Boolean get() = drawn > seen * 0.9f

        /** Drawn mostly in dark colours, with hardly anything bright in it: lost on Ondo's dark grounds. */
        val isDark: Boolean get() = dark >= drawn * 0.4f && bright <= drawn * 0.15f
    }

    /** The measure of a logo, dark or not ([needsLight], [TitleLogos]): a grid of its pixels, a small copy of it. */
    internal fun tally(logo: Bitmap): Tally {
        val stepX = (logo.width / SAMPLES).coerceAtLeast(1)
        val stepY = (logo.height / SAMPLES).coerceAtLeast(1)
        var seen = 0
        var drawn = 0
        var dark = 0
        var bright = 0
        var coloured = 0
        for (y in stepY / 2 until logo.height step stepY) for (x in stepX / 2 until logo.width step stepX) {
            val pixel = logo.getPixel(x, y)
            seen++
            if (pixel ushr 24 < 128) continue
            drawn++
            val shine = shine(pixel)
            if (shine < DARK) dark++ else if (shine > BRIGHT) bright++
            if (chroma(pixel) > COLOURED) coloured++
        }
        return Tally(seen, drawn, dark, bright, coloured)
    }

    /** How far apart a pixel's channels are, 0 to 255: nothing for black, greys and white. */
    private fun chroma(pixel: Int): Int {
        val red = pixel shr 16 and 0xFF
        val green = pixel shr 8 and 0xFF
        val blue = pixel and 0xFF
        return maxOf(red, green, blue) - minOf(red, green, blue)
    }

    /** Past this [chroma], a pixel has a colour of its own: a tinted black does not. */
    private const val COLOURED = 32

    /** The colour's relative luminance, its gamma taken as a square. */
    private fun shine(pixel: Int): Float {
        val red = (pixel shr 16 and 0xFF) / 255f
        val green = (pixel shr 8 and 0xFF) / 255f
        val blue = (pixel and 0xFF) / 255f
        return 0.2126f * red * red + 0.7152f * green * green + 0.0722f * blue * blue
    }
}

/** Decides [url]'s ground ([LogoGrounds]) as its picture is decoded; the picture itself is left as it is. */
internal class LogoGroundCheck(private val url: String) : Transformation() {
    override val cacheKey: String = "logoGround"

    override suspend fun transform(input: Bitmap, size: Size): Bitmap {
        LogoGrounds.keep(url, LogoGrounds.needsLight(input))
        return input
    }
}

/** How a title's logo (TMDb's) is shown on Ondo's dark grounds ([TitleLogos]). */
internal enum class TitleLogoInk {
    /** As it was made: it reads. */
    AS_IS,

    /** In white: drawn in black or dark greys only, it would not be seen. */
    WHITE,

    /** Not at all, the title's name instead: dark with colours a tint would lose, or hardly anything drawn. */
    NAME,
}

/**
 * How each title logo is shown, by its address: the measure of the channels' logos ([LogoGrounds.tally]), taken once as
 * the picture is decoded (in the background, before it shows) and kept.
 */
internal object TitleLogos {
    private val inks = LruCache<String, TitleLogoInk>(1_024)

    /** Null until [url]'s picture has been decoded. */
    fun ink(url: String): TitleLogoInk? = inks.get(url)

    fun keep(url: String, ink: TitleLogoInk) {
        inks.put(url, ink)
    }

    /** Below this share of its pixels drawn, there is nothing to read. */
    private const val EMPTY = 0.02f

    /** The most of a dark logo that may have a colour for it still to be drawn in white. */
    private const val TINTED = 0.1f

    fun inkFor(logo: Bitmap): TitleLogoInk {
        val tally = LogoGrounds.tally(logo)
        return when {
            tally.drawn <= tally.seen * EMPTY -> TitleLogoInk.NAME
            tally.hasItsOwnGround || !tally.isDark -> TitleLogoInk.AS_IS
            tally.coloured <= tally.drawn * TINTED -> TitleLogoInk.WHITE
            else -> TitleLogoInk.NAME
        }
    }
}

/** Decides how [url]'s title logo is shown ([TitleLogos]) as its picture is decoded; the picture itself is left as it is. */
internal class TitleLogoCheck(private val url: String) : Transformation() {
    override val cacheKey: String = "titleLogo"

    override suspend fun transform(input: Bitmap, size: Size): Bitmap {
        if (TitleLogos.ink(url) == null) TitleLogos.keep(url, TitleLogos.inkFor(input))
        return input
    }
}
