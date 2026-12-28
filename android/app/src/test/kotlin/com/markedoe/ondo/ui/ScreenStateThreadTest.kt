package com.markedoe.ondo.ui

import androidx.lifecycle.viewModelScope
import com.markedoe.ondo.Fixtures
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.data.AppSettings
import com.markedoe.ondo.data.AppStore
import com.markedoe.ondo.data.FakeHttp
import com.markedoe.ondo.data.OndoRepository
import com.markedoe.ondo.endAndJoin
import java.util.Collections
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * What the view model works out off the main thread (Home, the Movies and Series tabs, Live, the guide, My List, the row
 * order, the posters' scores) is set for the screen from the main thread. It was set from a computation thread (`stateIn` fused
 * with the `flowOn` before it): a collector that does not dispatch, as a Compose test's composition, then recomposed on
 * that thread beside the main thread's frame ("Detected multithreaded access to SnapshotStateObserver").
 *
 * Each flow is collected without a dispatcher of its own (Unconfined), so it runs on the thread that set the value.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ScreenStateThreadTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val folder = TemporaryFolder()

    @Test
    fun everyScreenStateWorkedOutOffMainIsSetFromTheMainThread() {
        val store = AppStore(folder.root.resolve("app"))
        store.savePlaylists(listOf(Fixtures.playlist))
        store.saveSettings(AppSettings(activePlaylistId = Fixtures.PLAYLIST_ID))
        store.saveContent(Fixtures.PLAYLIST_ID, Fixtures.content.copy(fetchedAt = System.currentTimeMillis()))

        val executor = Executors.newSingleThreadExecutor { Thread(it, "main").apply { isDaemon = true } }
        val main = executor.asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val watching = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        var model: OndoViewModel? = null
        var failure: Throwable? = null
        try {
            val repository = OndoRepository(store, FakeHttp(emptyMap()), scope, metadata = Fixtures.metadata())
            // The default computation dispatcher (Dispatchers.Default), as in the app and in the TV Compose tests.
            val viewModel = runBlocking(main) { OndoViewModel(repository, Labels(), minutes = flowOf(Fixtures.NOW)) }
            model = viewModel
            val surfaces: Map<String, StateFlow<*>> = mapOf(
                "home" to viewModel.home,
                "movies" to viewModel.movies,
                "series" to viewModel.series,
                "rowOrder" to viewModel.rowOrder,
                "myList" to viewModel.myList,
                "live" to viewModel.live,
                "guide" to viewModel.guide,
                "posterScores" to viewModel.posterScores,
            )
            val setOn = Collections.synchronizedMap(mutableMapOf<String, MutableSet<String>>())
            surfaces.forEach { (name, flow) ->
                // The first value is the one there when collecting starts, on this thread: only the next ones count.
                var first = true
                watching.launch {
                    flow.collect {
                        if (!first) synchronized(setOn) { setOn.getOrPut(name) { mutableSetOf() } += Thread.currentThread().name.substringBefore(" @") }
                        first = false
                    }
                }
            }
            val deadline = System.currentTimeMillis() + 20_000
            while (System.currentTimeMillis() < deadline && !(viewModel.home.value?.hero?.isNotEmpty() == true && setOn.keys.containsAll(listOf("home", "movies", "series")))) {
                Thread.sleep(20)
            }
            assertTrue("Home worked out with its carousel: $setOn", viewModel.home.value?.hero?.isNotEmpty() == true)
            assertTrue("each tab worked out: $setOn", setOn.keys.containsAll(listOf("home", "movies", "series")))
            synchronized(setOn) {
                setOn.forEach { (name, threads) -> assertEquals("$name set from", setOf("main"), threads) }
            }
        } catch (e: Throwable) {
            failure = e
            throw e
        } finally {
            watching.cancel()
            model?.let { runBlocking(main) { it.viewModelScope.cancel() } }
            scope.cancel()
            try {
                endAndJoin(*listOfNotNull(model?.viewModelScope, scope, watching).toTypedArray(), earlier = failure)
            } finally {
                Dispatchers.resetMain()
                main.close()
                executor.shutdownNow()
            }
        }
    }
}
