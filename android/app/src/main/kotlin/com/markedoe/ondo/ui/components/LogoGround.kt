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
        val stepX = (logo.width / SAMPLES).coerceAtLeast(1)
        val stepY = (logo.height / SAMPLES).coerceAtLeast(1)
        var seen = 0
        var drawn = 0
        var dark = 0
        var bright = 0
        for (y in stepY / 2 until logo.height step stepY) for (x in stepX / 2 until logo.width step stepX) {
            val pixel = logo.getPixel(x, y)
            seen++
            if (pixel ushr 24 < 128) continue
            drawn++
            val shine = shine(pixel)
            if (shine < DARK) dark++ else if (shine > BRIGHT) bright++
        }
        // A picture with a ground of its own (hardly a hole in it) shows as it was made.
        if (drawn == 0 || drawn > seen * 0.9f) return false
        // Its white parts would be lost in turn on the light ground: they already show on the dark one.
        return dark >= drawn * 0.4f && bright <= drawn * 0.15f
    }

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
