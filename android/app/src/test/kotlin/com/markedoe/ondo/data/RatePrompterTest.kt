package com.markedoe.ondo.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.markedoe.ondo.Fixtures
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.core.library.RatePrompt
import com.markedoe.ondo.core.library.RatePromptState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The rating prompt in the app (docs/RATING.md): Google Play's card asked for only when the viewer is back on a page
 * after a title watched to the end, never at launch, in a Kids profile, during playback, after an error or on a TV;
 * the titles counted once each, in the profile they played in.
 */
@RunWith(RobolectricTestRunner::class)
class RatePrompterTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()
    @get:Rule val folder = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val prefs = context.getSharedPreferences("rate_prompt_test", Context.MODE_PRIVATE).apply { edit().clear().commit() }
    private val day = 86_400L
    private var clock = 1_800_000_000L

    /** A viewer engaged for long enough: five titles over more than a week, never asked. */
    private val engaged = RatePromptState(firstFinishedAt = clock - 10 * day, titlesFinished = 5)

    private fun TestScope.prompter(state: RatePromptState? = engaged): RatePrompter {
        state?.let {
            prefs.edit()
                .putLong("first_finished_at", it.firstFinishedAt ?: -1L)
                .putInt("titles_finished", it.titlesFinished)
                .commit()
        }
        return RatePrompter({ prefs }, version = "2.3.0", scope = backgroundScope, io = Dispatchers.Unconfined, now = { clock })
    }

    private val onAPage = RatePrompter.Situation(kids = false, playing = false, playlistLoaded = true)

    @Test
    fun anEngagedViewerBackOnAPageAfterATitleIsAskedOncePerVersion() = runTest {
        val prompter = prompter()
        prompter.titleFinished(kids = false)
        assertTrue(prompter.pending)
        assertTrue(prompter.take(television = false) { onAPage })
        assertEquals("2.3.0", prompter.stored().askedVersion)
        assertEquals(clock, prompter.stored().lastAskedAt)
        // Another title in the same version: never again.
        clock += 200 * day
        prompter.titleFinished(kids = false)
        assertFalse(prompter.take(television = false) { onAPage })
    }

    @Test
    fun neverAtLaunchNorWhileBrowsing() = runTest {
        val prompter = prompter()
        // Nothing finished since the app started: the situation is not even read.
        assertFalse(prompter.pending)
        assertFalse(prompter.take(television = false) { error("read at launch") })
        assertEquals(null, prompter.stored().lastAskedAt)
    }

    @Test
    fun neverInAKidsProfile() = runTest {
        val prompter = prompter()
        // A title finished in a Kids profile is neither counted nor a moment to ask.
        prompter.titleFinished(kids = true)
        assertFalse(prompter.pending)
        assertEquals(5, prompter.stored().titlesFinished)
        assertFalse(prompter.take(television = false) { onAPage })
        // A title finished elsewhere, then the viewer back in a Kids profile.
        prompter.titleFinished(kids = false)
        assertFalse(prompter.take(television = false) { onAPage.copy(kids = true) })
        assertEquals(null, prompter.stored().lastAskedAt)
    }

    @Test
    fun neverDuringPlayback() = runTest {
        val prompter = prompter()
        prompter.titleFinished(kids = false)
        // The player in picture in picture over the pages.
        assertFalse(prompter.take(television = false) { onAPage.copy(playing = true) })
        assertEquals(null, prompter.stored().lastAskedAt)
    }

    @Test
    fun neverAfterAnErrorNorWithoutAPlaylistNorOnATelevision() = runTest {
        val prompter = prompter()
        prompter.titleFinished(kids = false)
        prompter.playbackFailed()
        assertFalse(prompter.take(television = false) { onAPage })
        prompter.titleFinished(kids = false)
        assertFalse(prompter.take(television = false) { onAPage.copy(playlistLoaded = false) })
        prompter.titleFinished(kids = false)
        assertFalse(prompter.take(television = true) { onAPage })
        assertEquals(null, prompter.stored().lastAskedAt)
    }

    @Test
    fun aNewViewerIsNotAskedBeforeFiveTitlesAndAWeek() = runTest {
        val prompter = prompter(state = null)
        repeat(RatePrompt.TITLES) {
            prompter.titleFinished(kids = false)
            assertFalse("title ${it + 1}", prompter.take(television = false) { onAPage })
            clock += day
        }
        clock += 3 * day
        prompter.titleFinished(kids = false)
        assertTrue(prompter.take(television = false) { onAPage })
    }

    /** The repository tells of a title watched to the end once, as it ends, with its profile: not at each save after. */
    @Test
    fun theRepositoryTellsOfEachTitleWatchedToTheEndOnce() = runTest {
        val store = AppStore(folder.root)
        store.savePlaylists(listOf(Fixtures.playlist))
        store.saveContent(Fixtures.PLAYLIST_ID, Fixtures.content)
        store.saveSettings(AppSettings(activePlaylistId = Fixtures.PLAYLIST_ID))
        val repository = OndoRepository(store, FakeHttp(emptyMap()), backgroundScope, now = { Fixtures.NOW }, io = StandardTestDispatcher(testScheduler), mainProfileName = "Me")
        repository.bootstrap()
        repository.state.first { it.isReady && it.content.movies.isNotEmpty() }
        val told = mutableListOf<Boolean>()
        repository.onTitleFinished = { kids -> told += kids }

        val movie = Fixtures.northernLights
        assertNotNull(repository.playRequest(movie))
        val key = "${Fixtures.PLAYLIST_ID}|MOVIE|${movie.id}|"
        repository.recordProgress(key, 600.0, 6000.0)
        assertEquals(emptyList<Boolean>(), told)
        repository.recordProgress(key, 5990.0, 6000.0)
        repository.recordProgress(key, 6000.0, 6000.0)
        assertEquals(listOf(false), told)
        repository.playbackEnded()

        // In a Kids profile: told so, and the prompter leaves it out.
        val kids = requireNotNull(repository.addProfile("Kids", 4, "pawprint.fill", isKids = true, pin = null))
        repository.switchProfile(kids.id)
        repository.state.first { it.activeProfile.id == kids.id }
        val other = Fixtures.glassCity
        assertNotNull(repository.playRequest(other))
        repository.recordProgress("${Fixtures.PLAYLIST_ID}|MOVIE|${other.id}|", 6000.0, 6000.0)
        assertEquals(listOf(false, true), told)
    }
}
