package com.markedoe.ondo.core.library

import com.markedoe.ondo.core.model.PlaylistContent

/**
 * The items of a list downloaded again, those that did not change being the objects of [previous]: a playlist's refresh
 * brings nearly the same titles, and a second copy of a large catalogue, however short its life, fills a TV's memory.
 * What was built from the titles kept stays true too, being the same objects.
 */
internal class Unchanged<T : Any>(private val previous: List<T>, private val id: (T) -> String) {
    /** The next item expected: a refresh lists its items in the same order, but for a few. */
    private var next = 0

    /** Where each id is in [previous]; made at the first item out of place. */
    private val places: Map<String, Int> by lazy(LazyThreadSafetyMode.NONE) {
        HashMap<String, Int>(previous.size * 4 / 3 + 1).also { map -> for (i in previous.indices) map.putIfAbsent(id(previous[i]), i) }
    }

    /** [item], or the equal one of [previous]. */
    fun of(item: T): T {
        if (previous.isEmpty()) return item
        val key = id(item)
        val place = if (next < previous.size && id(previous[next]) == key) next else places[key] ?: return item
        next = place + 1
        return previous[place].takeIf { it == item } ?: item
    }

    /** [items], or [previous] itself when it holds the same ones in the same order. */
    fun list(items: List<T>): List<T> =
        if (items === previous || items.size == previous.size && items.indices.all { items[it] === previous[it] }) previous else items

    /** The same in one step, for a list already read. */
    fun of(items: List<T>): List<T> {
        if (items === previous || previous.isEmpty()) return if (items.isEmpty()) previous else items
        var changed = false
        val kept = items.map { item -> of(item).also { if (it !== item) changed = true } }
        return if (changed) list(kept) else items
    }
}

/**
 * This catalogue with the lists and items of [previous] that did not change, as the same objects ([Unchanged]).
 * [PlaylistContent.holdsSameAs] says whether anything did.
 */
fun PlaylistContent.reusing(previous: PlaylistContent): PlaylistContent {
    if (previous === this) return this
    return copy(
        channels = Unchanged(previous.channels) { it.id }.of(channels),
        movies = Unchanged(previous.movies) { it.id }.of(movies),
        series = Unchanged(previous.series) { it.id }.of(series),
        liveCategories = if (liveCategories == previous.liveCategories) previous.liveCategories else liveCategories,
        movieCategories = if (movieCategories == previous.movieCategories) previous.movieCategories else movieCategories,
        seriesCategories = if (seriesCategories == previous.seriesCategories) previous.seriesCategories else seriesCategories,
        providerEpgUrls = if (providerEpgUrls == previous.providerEpgUrls) previous.providerEpgUrls else providerEpgUrls,
    )
}
