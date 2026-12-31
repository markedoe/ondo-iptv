package com.markedoe.ondo.ui

import android.os.Looper
import androidx.lifecycle.viewModelScope
import com.markedoe.ondo.Fixtures
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.data.AppSettings
import com.markedoe.ondo.data.AppStore
import com.markedoe.ondo.data.FakeHttp
import com.markedoe.ondo.data.OndoRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * The view model of the Compose tests ([composeTestComputation]) sets every screen state it works out from the main
 * thread, as the composition of a Compose test needs: set from a computation thread, a composition that does not
 * dispatch (the v1 rules' UnconfinedTestDispatcher) recomposed there, beside the main thread's frame ("Detected
 * multithreaded access to SnapshotStateObserver", TelevisionLibraryTest). With the app's Dispatchers.Default this test
 * fails: the states are set from DefaultDispatcher workers.
 *
 * Each flow is collected without a dispatcher of its own (Unconfined), as that composition does, so it runs on the
 * thread that set the value; every flow listed is asserted (each goes from null to a worked-out state).
 */
@RunWith(RobolectricTestRunner::class)
class ScreenStateThreadTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val folder = TemporaryFolder()

    @Test
    fun everyScreenStateOfTheComposeTestsViewModelIsSetFromTheMainThread() {
        val store = AppStore(folder.root)
        store.savePlaylists(listOf(Fixtures.playlist))
        store.saveSettings(AppSettings(activePlaylistId = Fixtures.PLAYLIST_ID))
        store.saveContent(Fixtures.PLAYLIST_ID, Fixtures.content.copy(fetchedAt = Fixtures.NOW))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val watching = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val repository = OndoRepository(store, FakeHttp(emptyMap()), scope, metadata = Fixtures.metadata(), now = { Fixtures.NOW })
        val viewModel = OndoViewModel(repository, Labels(), computation = composeTestComputation, minutes = flowOf(Fixtures.NOW))
        try {
            val surfaces: Map<String, StateFlow<*>> = mapOf(
                "home" to viewModel.home,
                "movies" to viewModel.movies,
                "series" to viewModel.series,
                "live" to viewModel.live,
                "guide" to viewModel.guide,
                "myList" to viewModel.myList,
                "rowOrder" to viewModel.rowOrder,
            )
            // The thread itself, not its name: with coroutine debugging on, a name carries " @coroutine#N".
            val main = Looper.getMainLooper().thread
            val setOn = java.util.concurrent.ConcurrentHashMap<String, MutableSet<Thread>>()
            surfaces.forEach { (name, flow) ->
                watching.launch {
                    flow.collect { value ->
                        if (value != null) setOn.getOrPut(name) { java.util.Collections.synchronizedSet(mutableSetOf()) } += Thread.currentThread()
                    }
                }
            }
            val deadline = System.currentTimeMillis() + 20_000
            while (System.currentTimeMillis() < deadline && !setOn.keys.containsAll(surfaces.keys)) {
                // The repository's files are read on other threads; what comes back runs on the main looper.
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertEquals("every state worked out", surfaces.keys.sorted(), setOn.keys.sorted())
            surfaces.keys.forEach { name ->
                val threads = setOn.getValue(name).toSet()
                assertTrue("$name set from ${threads.map { it.name }}", threads.all { it === main })
            }
        } finally {
            watching.cancel()
            viewModel.viewModelScope.cancel()
            scope.cancel()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
}
