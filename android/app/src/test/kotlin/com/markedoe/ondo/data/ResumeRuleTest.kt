package com.markedoe.ondo.data

import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.core.net.HttpClient
import com.markedoe.ondo.core.net.HttpException
import com.markedoe.ondo.ui.UiMappers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * One rule for a film left before its end: its page says "Resume" exactly when it starts where it was left and when it
 * is in Continue watching. A film left before 30 s said "Resume", started over and was not in the row.
 */
@RunWith(RobolectricTestRunner::class)
class ResumeRuleTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val folder = TemporaryFolder()

    private val list = "http://provider.example.com/list.m3u"

    private object Http : HttpClient {
        override suspend fun get(url: String, headers: Map<String, String>): ByteArray =
            "#EXTM3U\n#EXTINF:5400 group-title=\"Movies | Drama\",Quiet Water (2021)\nhttp://provider.example.com/quiet.mp4\n".toByteArray()

        override suspend fun post(url: String, headers: Map<String, String>, body: ByteArray, contentType: String): ByteArray =
            throw HttpException.BadStatus(404)
    }

    @Test
    fun thePageTheRowAndTheStartAgree() = runTest {
        val repository = OndoRepository(AppStore(folder.root), Http, backgroundScope, io = StandardTestDispatcher(testScheduler))
        repository.bootstrap()
        repository.state.first { it.isReady }
        assertTrue(repository.addPlaylist("Home", list).isSuccess)
        repository.state.first { it.content.movies.isNotEmpty() }
        val movie = repository.state.value.content.movies.first()
        // Left at (seconds), of a length (seconds; 0: unknown); resumed or not.
        val cases = listOf(
            Triple(5.0, 5_400.0, false),
            Triple(29.0, 5_400.0, false),
            Triple(30.0, 5_400.0, false),
            Triple(31.0, 5_400.0, true),
            Triple(2_000.0, 5_400.0, true),
            Triple(2_000.0, 0.0, true),
            Triple(5_390.0, 5_400.0, false),
        )
        for ((left, length, resumed) in cases) {
            val key = requireNotNull(requireNotNull(repository.playRequest(movie, fromStart = true)).progressKey)
            repository.recordProgress(key, left, length)
            repository.playbackEnded()
            testScheduler.runCurrent()
            val state = repository.state.value
            val case = "left at $left of $length"
            // What the button reads: progress not finished ([MovieDetailUiState.progress]).
            assertEquals("the page, $case", resumed, UiMappers.movieDetail(state, movie).progress?.finished == false)
            assertEquals("Continue watching, $case", resumed, state.library.continueWatching(state.activePlaylistId.orEmpty()).isNotEmpty())
            assertEquals("the start, $case", if (resumed) (left * 1_000).toLong() else 0L, repository.playRequest(movie)?.startPositionMs)
            repository.playbackEnded()
            testScheduler.runCurrent()
        }
    }
}
