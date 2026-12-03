package com.markedoe.ondo.data

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import com.google.android.play.core.review.ReviewManager
import com.google.android.play.core.review.ReviewManagerFactory
import com.markedoe.ondo.core.library.RatePrompt
import com.markedoe.ondo.core.library.RatePromptMoment
import com.markedoe.ondo.core.library.RatePromptState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Google Play's own rating card (In-App Review), behind what the app uses of it (a fake in tests). */
fun interface ReviewRequester {
    /** Asks Google Play for its card over [activity]; Google Play decides whether it shows (its quota). */
    fun request(activity: Activity)
}

/**
 * The In-App Review API: the manager made at the first ask only, nothing at launch. Whatever happens (no Google Play,
 * the quota reached, an error), the app goes on as before and says nothing (Google's guidance).
 */
class PlayReviewRequester(context: Context) : ReviewRequester {
    private val application = context.applicationContext
    private val manager: ReviewManager by lazy { ReviewManagerFactory.create(application) }

    override fun request(activity: Activity) {
        runCatching {
            manager.requestReviewFlow().addOnCompleteListener { task ->
                if (!task.isSuccessful || activity.isFinishing || activity.isDestroyed) return@addOnCompleteListener
                runCatching { manager.launchReviewFlow(activity, task.result) }
            }
        }
    }
}

/**
 * The rating prompt (docs/RATING.md): counts the titles watched to the end, and, when the viewer is back on a page after
 * one, tells whether to ask Google Play for its card ([RatePrompt] decides). What it counts stays on this device, in
 * its own preferences file, never synced nor backed up; read and written off the main thread, and only once a title
 * was finished: nothing at launch.
 */
class RatePrompter(
    private val preferences: () -> SharedPreferences,
    private val version: String,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** Seconds since 1970. */
    private val now: () -> Long = { System.currentTimeMillis() / 1000 },
) {
    private val lock = Mutex()

    /** A title was watched to the end, outside a Kids profile, since the viewer was last on a page. */
    @Volatile private var finishedTitle = false

    /** Playback ended on an error since the viewer was last on a page. */
    @Volatile private var failed = false

    /**
     * A film or an episode ([key]: its progress key) watched to the end in a profile ([kids]: a Kids one, which is never
     * asked nor counted). Each title is counted once ([RatePrompt.finished]).
     */
    fun titleFinished(key: String, kids: Boolean) {
        if (kids) return
        finishedTitle = true
        val at = now()
        scope.launch(io) { lock.withLock { write(RatePrompt.finished(read(), key, at)) } }
    }

    /** The player showed an error: no ask when the viewer is back, unless something plays well after it. */
    fun playbackFailed() {
        failed = true
    }

    /** The player starts a stream (another title, or another address after an error): an earlier error is over. */
    fun playbackStarted() {
        failed = false
    }

    /**
     * Ondo went to the background (no screen of it is seen, the player's included): a title finished before is no longer
     * a moment to ask, hours later when Ondo comes back.
     */
    fun appBackgrounded() {
        finishedTitle = false
        failed = false
    }

    /** Whether a title was watched to the end since the viewer was last on a page: only then is [take] worth calling. */
    val pending: Boolean get() = finishedTitle

    /** Where the viewer is when back on a page: the profile, whether something still plays, the playlist. */
    data class Situation(val kids: Boolean, val playing: Boolean, val playlistLoaded: Boolean)

    /**
     * The viewer is back on a page: whether to ask Google Play for its card now (the ask is then kept). Only after a
     * title watched to the end since the last time ([situation] is not even read otherwise): at launch, nothing is read.
     */
    suspend fun take(television: Boolean, situation: () -> Situation): Boolean {
        val finished = finishedTitle
        val error = failed
        finishedTitle = false
        failed = false
        if (!finished) return false
        val where = situation()
        return withContext(io) {
            lock.withLock {
                val state = read()
                val moment = RatePromptMoment(
                    now(), version, finishedTitle = true, kids = where.kids, playing = where.playing,
                    playlistLoaded = where.playlistLoaded, failed = error, television = television,
                )
                RatePrompt.shouldAsk(state, moment).also { ask -> if (ask) write(RatePrompt.asked(state, moment.now, version)) }
            }
        }
    }

    /** What is kept (tests). */
    suspend fun stored(): RatePromptState = withContext(io) { lock.withLock { read() } }

    private fun read(): RatePromptState {
        val prefs = preferences()
        return RatePromptState(
            firstFinishedAt = prefs.getLong(FIRST_FINISHED_AT, -1L).takeIf { it >= 0 },
            titlesFinished = prefs.getInt(TITLES_FINISHED, 0),
            lastAskedAt = prefs.getLong(LAST_ASKED_AT, -1L).takeIf { it >= 0 },
            askedVersion = prefs.getString(ASKED_VERSION, null),
            countedKeys = prefs.getStringSet(COUNTED_KEYS, null).orEmpty().sorted(),
        )
    }

    private fun write(state: RatePromptState) {
        val editor = preferences().edit()
        state.firstFinishedAt?.let { editor.putLong(FIRST_FINISHED_AT, it) } ?: editor.remove(FIRST_FINISHED_AT)
        editor.putInt(TITLES_FINISHED, state.titlesFinished)
        state.lastAskedAt?.let { editor.putLong(LAST_ASKED_AT, it) } ?: editor.remove(LAST_ASKED_AT)
        state.askedVersion?.let { editor.putString(ASKED_VERSION, it) } ?: editor.remove(ASKED_VERSION)
        if (state.countedKeys.isEmpty()) editor.remove(COUNTED_KEYS) else editor.putStringSet(COUNTED_KEYS, state.countedKeys.toSet())
        editor.apply()
    }

    companion object {
        /** The preferences file: this device's own (the app is not backed up: `allowBackup` false). */
        const val FILE = "rate_prompt"
        private const val FIRST_FINISHED_AT = "first_finished_at"
        private const val TITLES_FINISHED = "titles_finished"
        private const val LAST_ASKED_AT = "last_asked_at"
        private const val ASKED_VERSION = "asked_version"
        private const val COUNTED_KEYS = "counted_keys"
    }
}

/** The package Google Play lists Ondo under (the debug build's `.debug` is not on the store). */
const val STORE_PACKAGE = "com.markedoe.ondo"

/** Google Play's page of Ondo, in the Play Store app. */
fun storeListingIntent(): Intent =
    Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$STORE_PACKAGE")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

/** Whether an app opens Google Play's page of Ondo (most TVs without Google Play have none). */
fun Context.canOpenStoreListing(): Boolean = storeListingIntent().resolveActivity(packageManager) != null

/**
 * Settings → Rate Ondo: Google Play's page of Ondo, where the viewer rates it when they choose; in a browser when no app
 * opens `market://` (a phone without the Play Store). Never the In-App Review card, which may not show.
 */
fun Context.openStoreListing() {
    try {
        startActivity(storeListingIntent())
    } catch (_: ActivityNotFoundException) {
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$STORE_PACKAGE")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
