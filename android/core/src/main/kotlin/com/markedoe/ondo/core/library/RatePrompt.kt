package com.markedoe.ondo.core.library

import kotlinx.serialization.Serializable

/**
 * What the device keeps for the rating prompt (docs/RATING.md), on this device only, never synced: when the first title
 * was watched to the end, how many were (each title once), when the system's prompt was last asked for and for which version of the app.
 * Times in seconds since 1970.
 */
@Serializable
data class RatePromptState(
    val firstFinishedAt: Long? = null,
    val titlesFinished: Int = 0,
    val lastAskedAt: Long? = null,
    val askedVersion: String? = null,
    /** The titles counted so far (their progress keys), each only once; emptied once [RatePrompt.TITLES] are. */
    val countedKeys: List<String> = emptyList(),
)

/**
 * The moment the app may ask: [finishedTitle] a film or an episode was just watched to the end and the viewer is back
 * on a page, [playing] something still plays (picture in picture, multiview), [playlistLoaded] the playlist in use
 * loaded, [failed] playback ended on an error, [television] the device is a TV.
 */
@Serializable
data class RatePromptMoment(
    val now: Long,
    val version: String,
    val finishedTitle: Boolean,
    val kids: Boolean = false,
    val playing: Boolean = false,
    val playlistLoaded: Boolean = true,
    val failed: Boolean = false,
    val television: Boolean = false,
)

/**
 * When the apps ask the system to show its rating prompt (docs/RATING.md, `fixtures/rate-prompt`, the same rules as the
 * Swift `RatePrompt`): only the system's own prompt, at a natural pause after a title watched to the end, once the viewer
 * is engaged, never in a Kids profile, during playback, after an error or on a TV; at most once per version of the app,
 * and [DAYS_BETWEEN_ASKS] days apart. The system decides whether its prompt shows.
 */
object RatePrompt {
    /** Titles (films or episodes) watched to the end before the first ask. */
    const val TITLES = 5

    /** Days since the first title watched to the end. */
    const val DAYS_SINCE_FIRST = 7

    /** Days between two asks (the systems cap their prompt anyway). */
    const val DAYS_BETWEEN_ASKS = 120

    private const val DAY = 86_400L

    /**
     * A film or an episode ([key]: its progress key) watched to the end at [now]: counted once, a title watched again or
     * sought back past its end is not counted twice. Past [TITLES] nothing more is counted, and the keys are dropped.
     */
    fun finished(state: RatePromptState, key: String, now: Long): RatePromptState {
        if (state.titlesFinished >= TITLES || key in state.countedKeys) return state
        val titles = state.titlesFinished + 1
        return state.copy(
            firstFinishedAt = state.firstFinishedAt ?: now,
            titlesFinished = titles,
            countedKeys = if (titles >= TITLES) emptyList() else state.countedKeys + key,
        )
    }

    /** The system's prompt asked for at [now], for [version]. */
    fun asked(state: RatePromptState, now: Long, version: String): RatePromptState =
        state.copy(lastAskedAt = now, askedVersion = version)

    /** Whether to ask the system for its prompt at [moment]. */
    fun shouldAsk(state: RatePromptState, moment: RatePromptMoment): Boolean {
        if (!moment.finishedTitle || moment.kids || moment.playing || !moment.playlistLoaded || moment.failed || moment.television) return false
        val first = state.firstFinishedAt ?: return false
        if (state.titlesFinished < TITLES || moment.now - first < DAYS_SINCE_FIRST * DAY) return false
        if (state.askedVersion == moment.version) return false
        val last = state.lastAskedAt ?: return true
        return moment.now - last >= DAYS_BETWEEN_ASKS * DAY
    }
}
