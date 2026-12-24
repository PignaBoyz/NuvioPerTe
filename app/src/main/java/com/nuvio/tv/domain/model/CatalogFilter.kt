package com.nuvio.tv.domain.model

import java.io.Serializable

enum class CatalogSort { DEFAULT, RATING, NEWEST, OLDEST, TITLE }

/** On-demand filter and two-level sort applied to the titles of an open catalog or folder. */
data class CatalogFilter(
    val yearFrom: Int? = null,
    val yearTo: Int? = null,
    val minRating: Float? = null,
    val genre: String? = null,
    val sort: CatalogSort = CatalogSort.DEFAULT,
    val thenSort: CatalogSort = CatalogSort.DEFAULT
) : Serializable {
    val isActive: Boolean
        get() = this != CatalogFilter() && (hasConditions || sort != CatalogSort.DEFAULT)

    private val hasConditions: Boolean
        get() = yearFrom != null || yearTo != null || minRating != null || genre != null

    fun applyTo(items: List<MetaPreview>): List<MetaPreview> {
        if (!isActive) return items
        val kept = items.distinctBy { "${it.apiType}:${it.id}" }.filter(::matches)
        return if (sort == CatalogSort.DEFAULT) kept else kept.sortedWith(comparator())
    }

    private fun matches(item: MetaPreview): Boolean {
        if (yearFrom != null || yearTo != null) {
            val year = item.releaseYear() ?: return false
            // Bounds picked in the wrong order still describe the same range.
            val from = if (yearFrom != null && yearTo != null) minOf(yearFrom, yearTo) else yearFrom
            val to = if (yearFrom != null && yearTo != null) maxOf(yearFrom, yearTo) else yearTo
            if (from != null && year < from) return false
            if (to != null && year > to) return false
        }
        if (minRating != null && (item.imdbRating ?: return false) < minRating) return false
        return genre == null || item.genres.any { it.equals(genre, ignoreCase = true) }
    }

    private fun comparator(): Comparator<MetaPreview> {
        val hasSecond = thenSort != CatalogSort.DEFAULT && thenSort != sort
        // With a second criterion, ratings are grouped by whole number (8.0-8.9 together):
        // on exact decimals the second criterion would almost never matter.
        val first = comparatorFor(sort, groupRatings = hasSecond)
        val ordered = if (hasSecond) first.then(comparatorFor(thenSort, groupRatings = false)) else first
        return ordered.then(comparatorFor(CatalogSort.RATING, groupRatings = false))
    }

    private fun comparatorFor(sort: CatalogSort, groupRatings: Boolean): Comparator<MetaPreview> = when (sort) {
        CatalogSort.DEFAULT -> Comparator { _, _ -> 0 }
        CatalogSort.RATING -> compareByDescending { item ->
            val rating = item.imdbRating ?: -1f
            if (groupRatings) kotlin.math.floor(rating) else rating
        }
        CatalogSort.NEWEST -> compareByDescending { it.releaseYear() ?: Int.MIN_VALUE }
        CatalogSort.OLDEST -> compareBy { it.releaseYear() ?: Int.MAX_VALUE }
        CatalogSort.TITLE -> compareBy { it.name.lowercase() }
    }
}

private val RELEASE_YEAR = Regex("""\b(19|20)\d{2}\b""")

/** First year in the release info ("2019-2023" gives 2019), otherwise in the release date. */
fun MetaPreview.releaseYear(): Int? =
    (releaseInfo?.let { RELEASE_YEAR.find(it) } ?: released?.let { RELEASE_YEAR.find(it) })?.value?.toIntOrNull()
