package com.markedoe.ondo.data

import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.core.model.Channel
import com.markedoe.ondo.core.model.Movie
import com.markedoe.ondo.core.model.PlaylistContent
import com.markedoe.ondo.core.model.Series
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test

/**
 * The state is compared at each of its changes, on the main thread: never title by title, which for a large catalogue
 * against its nearly identical refresh held the screen for over a second.
 */
class CatalogueComparisonTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private var compared = 0

    /** A list of the catalogue that counts how many times it is compared or hashed, item by item. */
    private inner class Counted<T>(private val items: List<T>) : AbstractList<T>() {
        override val size get() = items.size
        override fun get(index: Int) = items[index]
        override fun equals(other: Any?): Boolean = super.equals(other).also { compared++ }
        override fun hashCode(): Int = super.hashCode().also { compared++ }
    }

    private fun content() = PlaylistContent(
        channels = Counted(List(50) { Channel(id = "c$it", name = "Channel $it", categoryId = "live", streamUrl = "http://stream.example.com/$it") }),
        movies = Counted(List(50) { Movie(id = "m$it", name = "Quiet Water $it", categoryId = "films", streamUrl = "http://stream.example.com/$it.mp4") }),
        series = Counted(List(50) { Series(id = "s$it", name = "Long Road $it", categoryId = "shows") }),
        fetchedAt = 1L,
    )

    @Test
    fun aRefreshedCatalogueIsNotComparedWithTheOneItReplaces() {
        val state = MutableStateFlow(OndoState(content = content()))
        val refreshed = content()
        state.update { it.copy(content = refreshed) }
        assertSame("the new catalogue is shown, equal or not", refreshed, state.value.content)
        assertNotEquals(state.value, state.value.copy(content = content()))
        // As a screen's key.
        assertNotEquals(listOf<Any>("movies", refreshed), listOf<Any>("movies", content()))
        assertEquals("another change of the state, the same catalogue", state.value, state.value.copy())
        state.value.hashCode()
        assertEquals("titles compared one by one", 0, compared)
    }
}
