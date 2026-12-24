package com.nuvio.tv.domain.model

/** Stored as JSON: this package is excluded from renaming, so marks survive app updates. */
data class TasteMark(
    val id: String,
    val imdbId: String?,
    val name: String,
    val genres: List<String>,
    val liked: Boolean
)

fun TasteMark.isFor(item: MetaPreview): Boolean =
    id == item.id || (imdbId != null && (imdbId == item.imdbId || imdbId == item.id)) || id == item.imdbId
