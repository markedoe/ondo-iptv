package com.markedoe.ondo.core.library

/**
 * The titles of a person's page, each film and each series once. The grouping of the versions ([FilmVersions]) goes by the
 * titles, and a provider that lists a film once per language gives it a title in each: the grouping keeps them apart, but
 * TMDb's credits say that both are the same work ([MetadataTitles.matchWorks]).
 */
object CreditedTitles {
    /**
     * [list] with one title per work: the one TMDb's titles name first (in the viewer's language, then the original). Those
     * of a work whose provider gives them two different TMDb ids all stay: one of them is another title.
     *
     * [versions]: a title's own versions, any of which can be the one credited; [works]: the work of each title credited, by
     * its id, in the order TMDb's titles name them.
     */
    fun <T> oncePerWork(list: List<T>, versions: (T) -> List<T>, id: (T) -> String, tmdbId: (T) -> Int?, works: LinkedHashMap<String, Int>): List<T> {
        if (list.size < 2 || works.isEmpty()) return list
        val order = HashMap<String, Int>()
        works.keys.forEachIndexed { index, key -> order[key] = index }

        class Card(val title: T, val work: Int, val order: Int, val provider: Int?)
        val cards = list.mapNotNull { title ->
            val all = versions(title)
            val credited = all.map(id).filter { (works[it] ?: 0) > 0 }.minByOrNull { order.getValue(it) } ?: return@mapNotNull null
            Card(title, works.getValue(credited), order.getValue(credited), all.firstNotNullOfOrNull { version -> tmdbId(version)?.takeIf { it > 0 } })
        }
        val leftOut = HashSet<String>()
        for (same in cards.groupBy { it.work }.values) {
            if (same.size < 2 || same.mapNotNullTo(HashSet()) { it.provider }.size > 1) continue
            val shown = same.minBy { it.order }
            for (card in same) if (card !== shown) leftOut += id(card.title)
        }
        return if (leftOut.isEmpty()) list else list.filter { id(it) !in leftOut }
    }
}
