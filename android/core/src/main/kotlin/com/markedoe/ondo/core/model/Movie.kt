package com.markedoe.ondo.core.model

import kotlinx.serialization.Serializable

/** A video on demand. */
@Serializable
data class Movie(
    val id: String,
    val name: String,
    val posterUrl: String? = null,
    @Serializable(with = SharedText::class) val categoryId: String,
    val streamUrl: String,
    val rating: Double? = null,
    val year: Int? = null,
    /** When the provider added it, in epoch **seconds**. */
    val addedAt: Long? = null,
    val plot: String? = null,
    val xtreamStreamId: Int? = null,
    @Serializable(with = SharedText::class) val containerExtension: String? = null,
    val headers: HttpHeaders? = null,
    /** The film's TMDb id as the provider's list gives it (Xtream `tmdb`), a positive number only; see `FilmVersions`. */
    val tmdbId: Int? = null,
)
