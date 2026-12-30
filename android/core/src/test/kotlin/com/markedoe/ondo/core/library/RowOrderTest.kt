package com.markedoe.ondo.core.library

import com.markedoe.ondo.core.HangGuard
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** The order of the rows of the Home, Movies and Series tabs (the same cases as the Swift `RowOrderTests`). */
class RowOrderTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private val action = RowOrder.categoryKey("movie-1", "Action")
    private val drama = RowOrder.categoryKey("movie-2", "  Drama   FR ")
    private val kids = RowOrder.categoryKey("movie-3", "Kids")

    private fun keys(rows: List<RowOrder.Row>) = rows.map { it.key }

    @Test
    fun aCategoryKeyHoldsItsIdAndItsNameFolded() {
        assertEquals("cat:movie-1|action", action)
        assertEquals("cat:movie-2|drama fr", drama)
        // Only A to Z fold; control characters go, and a bar in the ID cannot cut the key.
        assertEquals("cat:ab|Élan ÉtÉ", RowOrder.categoryKey("a|\nb", "Élan\tÉTÉ"))
    }

    @Test
    fun withoutASavedOrderTheRowsKeepTheirDefaultOrder() {
        val current = RowOrder.builtIns(series = false) + listOf(action, drama)
        assertEquals(current, keys(RowOrder.arrange(current, emptyList(), emptyList())))
        // Series have their award winners too, under the same key as movies.
        assertEquals(listOf("all", "continue", "mylist", "new", "trending", "awards"), RowOrder.builtIns(series = true))
    }

    @Test
    fun theSavedOrderAppliesAndNewCategoriesGoToTheEnd() {
        val current = listOf("all", "continue", action, drama, kids)
        val rows = RowOrder.arrange(current, listOf(drama, "all", action), listOf("continue"))
        assertEquals(listOf(drama, "all", action, "continue", kids), keys(rows))
        assertEquals(listOf("continue"), rows.filter { it.hidden }.map { it.key })
    }

    @Test
    fun aRemovedCategoryIsRememberedAndComesBackAtItsPlace() {
        val saved = listOf(drama, kids, "all", action)
        // Kids is gone from the playlist: not shown, but kept after Drama when the viewer moves the others.
        val without = listOf("all", action, drama)
        assertEquals(listOf(drama, "all", action), keys(RowOrder.arrange(without, saved, listOf(kids))))
        val moved = listOf("all", drama, action)
        val next = RowOrder.saving(moved, saved)
        assertEquals(listOf("all", drama, kids, action), next)
        // Hidden while gone, and hidden again when it comes back.
        val hidden = RowOrder.savingHidden(without, emptyList(), listOf(kids))
        assertEquals(listOf(kids), hidden)
        val back = RowOrder.arrange(without + kids, next, hidden)
        assertEquals(listOf("all", drama, kids, action), keys(back))
        assertEquals(listOf(kids), back.filter { it.hidden }.map { it.key })
    }

    @Test
    fun aCategoryRenumberedOrRenamedIsFoundByItsNameOrItsId() {
        val saved = listOf(drama, action)
        // The provider numbered Drama anew: found by its name.
        val renumbered = RowOrder.categoryKey("movie-20", "Drama FR")
        // Action renamed: found by its ID.
        val renamed = RowOrder.categoryKey("movie-1", "Action & Adventure")
        val rows = RowOrder.arrange(listOf("all", renamed, renumbered), saved, listOf(action))
        assertEquals(listOf(renumbered, renamed, "all"), keys(rows))
        assertEquals(listOf(renamed), rows.filter { it.hidden }.map { it.key })
        // Saved again, they take their new keys.
        assertEquals(listOf(renumbered, renamed, "all"), RowOrder.saving(keys(rows), saved))
    }

    @Test
    fun eachRowOnceWhateverTheSavedKeys() {
        val current = listOf("all", action)
        val rows = RowOrder.arrange(current, listOf(action, action, "all", "all", "cat:movie-1|other"), emptyList())
        assertEquals(listOf(action, "all"), keys(rows))
        assertEquals(listOf("all", action), RowOrder.saving(listOf("all", action), listOf("", "all", action)))
    }

    @Test
    fun homeRowsComeInTheirDefaultOrderTheChannelsLastUnlessThePlaylistIsLiveOnly() {
        assertEquals(
            listOf("continue-movies", "continue-series", "mylist", "new-movies", "new-series", "trending", "collections", "channels"),
            RowOrder.homeBuiltIns(hasVod = true, collections = true),
        )
        assertEquals(
            listOf("continue-movies", "continue-series", "mylist", "channels", "new-movies", "new-series", "trending"),
            RowOrder.homeBuiltIns(hasVod = false, collections = false),
        )
        // No Home key is taken for a category, nor for a Movies or Series row of another meaning.
        RowOrder.homeBuiltIns(hasVod = true, collections = true).forEach {
            assertEquals(false, it.startsWith(RowOrder.CATEGORY_PREFIX))
            assertEquals(true, RowOrder.isValidKey(it))
        }
    }

    @Test
    fun homeFollowsTheSavedOrderAndARowItDoesNotNameKeepsItsDefaultPlace() {
        val current = RowOrder.homeBuiltIns(hasVod = true, collections = false)
        // Saved on a device that shows collections: the rows the order does not name come after, in their default order.
        val rows = RowOrder.arrange(current, listOf("channels", "collections", "mylist", "continue-series"), listOf("new-movies", "collections"))
        assertEquals(listOf("channels", "mylist", "continue-series", "continue-movies", "new-movies", "new-series", "trending"), keys(rows))
        assertEquals(listOf("new-movies"), rows.filter { it.hidden }.map { it.key })
        // Saved again here, the collections a device without them does not show keep their place and their choice.
        val arranged = keys(rows)
        assertEquals(listOf("channels", "collections", "mylist", "continue-series", "continue-movies", "new-movies", "new-series", "trending"), RowOrder.saving(arranged, listOf("channels", "collections", "mylist", "continue-series")))
        assertEquals(listOf("collections", "new-movies"), RowOrder.savingHidden(arranged, listOf("new-movies"), listOf("new-movies", "collections")))
    }

    /**
     * Home's carousel is a hidden key of Home's record ([RowOrder.HOME_CAROUSEL]), never a row: a device that saves Home's
     * rows (this one, or one from before the carousel's switch) keeps it hidden or shown as it was.
     */
    @Test
    fun theCarouselIsAHiddenKeyOfHomeThatARowSaveKeeps() {
        assertEquals(false, RowOrder.carouselHidden(null))
        assertEquals(false, RowOrder.carouselHidden(listOf("trending")))
        val hidden = RowOrder.withCarousel(listOf("trending", "mylist"), shown = false)
        assertEquals(listOf("carousel", "mylist", "trending"), hidden)
        assertEquals(true, RowOrder.carouselHidden(hidden))
        assertEquals(listOf("mylist", "trending"), RowOrder.withCarousel(hidden, shown = true))
        // Not a row of Home: it never shows among them, nor is moved.
        val current = RowOrder.homeBuiltIns(hasVod = true, collections = false)
        assertEquals(false, RowOrder.HOME_CAROUSEL in current)
        assertEquals(current, keys(RowOrder.arrange(current, listOf("carousel"), hidden)))
        // A row hidden, or shown, afterwards: the carousel stays hidden.
        assertEquals(listOf("carousel", "trending"), RowOrder.savingHidden(current, listOf("trending"), hidden))
        assertEquals(listOf("carousel"), RowOrder.savingHidden(current, emptyList(), hidden))
        // A full list of hidden keys: the carousel's is kept, the last of the others giving way to it.
        val full = (1..com.markedoe.ondo.core.sync.SyncRows.MAX_KEYS).map { "cat:$it|z" }
        val withIt = RowOrder.withCarousel(full, shown = false)
        assertEquals(com.markedoe.ondo.core.sync.SyncRows.MAX_KEYS, withIt.size)
        assertEquals(true, RowOrder.carouselHidden(withIt))
        assertEquals(withIt, com.markedoe.ondo.core.sync.SyncRows("home", hidden = withIt, updatedAt = 1).normalized().hidden)
    }
}
