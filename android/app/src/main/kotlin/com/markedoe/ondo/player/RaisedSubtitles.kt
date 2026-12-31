package com.markedoe.ondo.player

import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.media3.common.Player
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView

/** What this modifier is on (the progress bar and what is under it) is what the subtitles rise above ([PlayerControls.coveredFrom]). */
internal fun Modifier.subtitlesAbove(controls: PlayerControls): Modifier = onGloballyPositioned {
    val height = it.findRootCoordinates().size.height
    if (height > 0) controls.bottomTop = it.boundsInRoot().top / height
}

/** What this modifier is on (the "Up next" panel) is what the subtitles rise above while it shows ([PlayerControls.coveredFrom]). */
@Composable
internal fun Modifier.subtitlesAboveUpNext(controls: PlayerControls): Modifier {
    DisposableEffect(controls) { onDispose { controls.upNextTop = null } }
    return onGloballyPositioned {
        val height = it.findRootCoordinates().size.height
        if (height > 0) controls.upNextTop = it.boundsInRoot().top / height
    }
}

/**
 * The subtitles of [playerView], above what the controls draw at the bottom ([raise]). Media3's view only moves the ones
 * without a place of their own (its bottom padding): pictures (PGS, DVB) and styled text (ASS, WebVTT) have one, so they
 * are given another while the controls show.
 */
@OptIn(UnstableApi::class)
internal class RaisedSubtitles(private val playerView: PlayerView) : Player.Listener {
    private val view: SubtitleView? = playerView.subtitleView
    private var cues: List<Cue> = emptyList()

    /** Where the bottom is covered from now, as last told ([raise]); null: clear. */
    var coveredFrom: Float? = null
        private set

    /** The height of a line of text, as a share of the view's: the size chosen for the subtitles, and the space between lines. */
    var textFraction: Float = SubtitleView.DEFAULT_TEXT_SIZE_FRACTION

    /** [player]'s subtitles from now on. This listener comes after the view's own: its cues are the last ones set. */
    fun follow(player: Player) {
        playerView.player?.removeListener(this)
        playerView.player = player
        player.addListener(this)
        cues = player.currentCues.cues
        if (coveredFrom != null) apply()
    }

    fun raise(coveredFrom: Float?) {
        if (coveredFrom == this.coveredFrom) return
        this.coveredFrom = coveredFrom
        apply()
    }

    override fun onCues(cueGroup: CueGroup) {
        cues = cueGroup.cues
        if (coveredFrom != null) apply()
    }

    private fun apply() {
        val view = view ?: return
        // Never past the middle of the picture, whatever is open at the bottom.
        val floor = coveredFrom?.let { (it - GAP).coerceAtLeast(0.4f) }
        view.setBottomPaddingFraction(if (floor == null) SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION else maxOf(1 - floor, SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION))
        val ratio = if (view.height > 0) view.width.toFloat() / view.height else 16f / 9
        view.setCues(if (floor == null) cues else raised(cues, floor, ratio, textFraction * LINE_SPACING))
    }

    companion object {
        /** Between the subtitles and the progress bar, as a share of the height. */
        private const val GAP = 0.02f

        /** A line's height for its text size (Inter, Roboto: about 1.17). */
        private const val LINE_SPACING = 1.2f

        /**
         * [cues] with the lowest one ending at [floor] (a share of the height, 0 at the top): those of the lower half
         * rise by the same amount and keep their places between them; the ones at the top, and those without a place
         * (the view's padding moves them), stay. [ratio] is the view's width over its height, [lineHeight] a line's
         * height as a share of it.
         */
        fun raised(cues: List<Cue>, floor: Float, ratio: Float, lineHeight: Float): List<Cue> {
            val bottoms = cues.map { bottom(it, ratio, lineHeight) }
            val lift = (bottoms.filterNotNull().maxOrNull() ?: return cues) - floor
            if (lift <= 0) return cues
            return cues.mapIndexed { index, cue ->
                val bottom = bottoms[index]
                if (bottom == null || bottom <= 0.5f) cue
                else cue.buildUpon().setLine(bottom - lift, Cue.LINE_TYPE_FRACTION).setLineAnchor(Cue.ANCHOR_TYPE_END).build()
            }
        }

        /** Where [cue] ends, as a share of the height; null without a place of its own, or for vertical text. */
        private fun bottom(cue: Cue, ratio: Float, lineHeight: Float): Float? {
            if (cue.line == Cue.DIMEN_UNSET || cue.verticalType != Cue.TYPE_UNSET) return null
            val bitmap = cue.bitmap
            val height = when {
                bitmap == null -> lineHeight * ((cue.text?.count { it == '\n' } ?: 0) + 1)
                cue.bitmapHeight != Cue.DIMEN_UNSET -> cue.bitmapHeight
                cue.size != Cue.DIMEN_UNSET -> cue.size * ratio * bitmap.height / bitmap.width
                else -> 0f
            }
            // A line number counts from the top, or from the bottom when negative (-1: the last line).
            val at = when {
                bitmap != null || cue.lineType != Cue.LINE_TYPE_NUMBER -> cue.line
                cue.line >= 0 -> cue.line * lineHeight
                else -> 1 + (cue.line + 1) * lineHeight
            }
            val bottom = when (cue.lineAnchor) {
                Cue.ANCHOR_TYPE_END -> at
                Cue.ANCHOR_TYPE_MIDDLE -> at + height / 2
                else -> at + height
            }
            // The view keeps text whole on the screen; a picture is drawn where it says.
            return if (bitmap == null) bottom.coerceAtMost(1f) else bottom
        }
    }
}
