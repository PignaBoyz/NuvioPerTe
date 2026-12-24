package com.nuvio.tv.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class CatalogFilterTest {

    private fun title(id: String, year: String?, rating: Float?, vararg genres: String) = MetaPreview(
        id = id, type = ContentType.MOVIE, name = id, poster = null, posterShape = PosterShape.POSTER,
        background = null, logo = null, description = null, releaseInfo = year,
        imdbRating = rating, genres = genres.toList()
    )

    private val items = listOf(
        title("old", "1957", 8.9f, "Dramma"),
        title("recent", "2019-2023", 8.1f, "Crime"),
        title("newest", "2024", 8.0f, "Azione"),
        title("weak", "2022", 5.5f, "Azione"),
        title("unknown", null, null)
    )

    private fun CatalogFilter.ids(list: List<MetaPreview> = items) = applyTo(list).map { it.id }

    @Test
    fun `inactive filter keeps the catalog untouched`() {
        assertFalse(CatalogFilter().isActive)
        assertFalse(CatalogFilter(thenSort = CatalogSort.NEWEST).isActive)
        assertEquals(items, CatalogFilter().applyTo(items))
    }

    @Test
    fun `year range is inclusive and accepts swapped bounds`() {
        assertEquals(listOf("recent", "weak"), CatalogFilter(yearFrom = 2019, yearTo = 2022).ids())
        assertEquals(listOf("recent", "weak"), CatalogFilter(yearFrom = 2022, yearTo = 2019).ids())
        assertEquals(listOf("old"), CatalogFilter(yearTo = 1957).ids())
    }

    @Test
    fun `rating and genre conditions combine`() {
        assertEquals(listOf("newest"), CatalogFilter(minRating = 8f, genre = "azione").ids())
    }

    @Test
    fun `second criterion orders titles within the same whole rating`() {
        val byRating = CatalogFilter(sort = CatalogSort.RATING)
        assertEquals(listOf("old", "recent", "newest", "weak", "unknown"), byRating.ids())
        assertEquals(
            listOf("newest", "recent", "old", "weak", "unknown"),
            byRating.copy(thenSort = CatalogSort.NEWEST).ids()
        )
    }

    @Test
    fun `titles without a year go last in both directions`() {
        assertEquals("unknown", CatalogFilter(sort = CatalogSort.NEWEST).ids().last())
        assertEquals("unknown", CatalogFilter(sort = CatalogSort.OLDEST).ids().last())
    }

    @Test
    fun `repeated titles appear once`() {
        assertEquals(5, CatalogFilter(sort = CatalogSort.TITLE).ids(items + items).size)
    }
}
