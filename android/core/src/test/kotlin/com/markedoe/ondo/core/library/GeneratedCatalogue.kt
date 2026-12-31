package com.markedoe.ondo.core.library

import com.markedoe.ondo.core.model.Movie
import com.markedoe.ondo.core.model.Series
import kotlin.random.Random

/** Tens of thousands of invented titles named as providers name them: tags in front and behind, years or none, TMDb ids or none. */
internal object GeneratedCatalogue {
    private val first = listOf("Le", "La", "The", "Une", "Quiet", "Été", "Château", "Nuit", "Shadow", "Long", "Père", "Forêt", "Golden", "L'", "Dernier", "Silent", "Noël", "Harbor", "German", "French", "Atmos", "Dolby")
    private val second = listOf("Water", "Transport", "Road", "étoiles", "Lumière", "Garçon", "River", "Voyage", "Night", "Cœur", "Storm", "Orchard", "English", "3D", "IT", "Dual", "Vision", "流浪", "Ночь")
    private val before = listOf("FR - ", "EN - ", "|FR| ", "[MULTI] ", "", "", "4K-FR - ", "FR-4K: ", "RU - ", "IT - ", "EN | ", "STFR| ", "ST FR - ", "|FR-4K DV| ", "✪ ")
    private val after = listOf("", " 4K", " VOSTFR", " (MULTI)", " (VOSTFR 4K)", " MULTI HDR", " - 3D", " HEVC", " (IT)", " DTS 5.1", " - Atmos", " DOLBY VISION", " FRENCH", " [VFF]", " TS", " Cam", " HDR10+")

    class Named(val name: String, val film: Int, val year: Int)

    fun name(random: Random, films: Int): Named {
        val film = random.nextInt(films)
        val number = if (film % 11 == 0) "${film % 5 + 1}" else "x${film / 800}"
        val title = "${first[film % first.size]} ${second[film / first.size % second.size]} $number"
        val year = 1960 + film % 67
        val dated = when (film % 3) { 0 -> " ($year)"; 1 -> " - $year"; else -> "" }
        val tags = after.random(random)
        return Named(before.random(random) + title + if (random.nextBoolean()) dated + tags else tags + dated, film, year)
    }

    fun movies(count: Int, seed: Int): List<Movie> {
        val random = Random(seed)
        return List(count) { index ->
            val named = name(random, count * 2 / 3)
            Movie(
                id = "$index", name = named.name, categoryId = "c${index % 120}", streamUrl = "http://stream.example.com/$index.mkv",
                year = named.year.takeIf { random.nextInt(4) > 0 }, tmdbId = (named.film + 1).takeIf { random.nextInt(3) > 0 },
            )
        }
    }

    fun series(count: Int, seed: Int): List<Series> {
        val random = Random(seed)
        return List(count) { index ->
            val named = name(random, count * 2 / 3)
            Series(
                id = "$index", name = named.name, categoryId = "s${index % 40}",
                year = named.year.takeIf { random.nextInt(4) > 0 }, tmdbId = (named.film + 1).takeIf { random.nextInt(3) > 0 },
            )
        }
    }

    /** [movies] as a refresh brings them: some gone, renamed, filed elsewhere or with another year, some new, a few moved. */
    fun refreshed(movies: List<Movie>, seed: Int): List<Movie> {
        val random = Random(seed)
        val kept = movies.mapNotNullTo(ArrayList()) { movie ->
            when (random.nextInt(100)) {
                0 -> null
                1 -> movie.copy(name = name(random, movies.size).name)
                2 -> movie.copy(categoryId = "c${random.nextInt(120)}")
                3 -> movie.copy(year = 1990 + random.nextInt(30))
                4 -> movie.copy(tmdbId = null)
                else -> movie
            }
        }
        repeat(movies.size / 200) { kept.add(random.nextInt(kept.size), kept.removeAt(random.nextInt(kept.size))) }
        repeat(movies.size / 100) { index -> kept.add(0, Movie(id = "new$index", name = name(random, movies.size).name, categoryId = "c1", streamUrl = "http://stream.example.com/new$index.mkv")) }
        return kept
    }
}
