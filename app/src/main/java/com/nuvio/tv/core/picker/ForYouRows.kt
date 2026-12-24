package com.nuvio.tv.core.picker

import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.isSeriesLikeType

/** A liked or watched title used to explain a row of suggestions. */
data class TasteAnchor(val name: String, val genres: List<String>, val liked: Boolean)

enum class ForYouReason { MOVIES, SERIES, AI_MOVIES, AI_SERIES, LIKED, WATCHED, GENRE }

/** [name] is the title or the genre the row is about. */
data class ForYouRow(val reason: ForYouReason, val name: String, val items: List<MetaPreview>)

object ForYouRows {
    private const val ROW_SIZE = 20
    private const val MAX_ANCHORS = 4
    private const val MAX_GENRES = 3
    private const val LIKED_GENRE = 0.3f

    /** The viewer's favourite genres, best first. */
    fun favouriteGenres(taste: Map<String, Float>): List<String> =
        taste.filterValues { it >= LIKED_GENRE }.entries.sortedByDescending { it.value }.take(MAX_GENRES).map { it.key }

    /**
     * Rows of the "Per te" area out of [titles], which are all unseen. A title appears once.
     * Rows shorter than [minRow] are left out. Without any known taste the best rated titles are
     * shown, with rows for the most common genres.
     */
    fun build(
        titles: List<MetaPreview>,
        taste: Map<String, Float>,
        anchors: List<TasteAnchor>,
        minRow: Int = 4
    ): List<ForYouRow> {
        val ranked = titles.distinctBy { it.imdbId ?: it.id }
            .map { it to TitlePicker.score(it, taste) }.sortedByDescending { it.second }.map { it.first }
        val used = HashSet<String>()
        val rows = mutableListOf<ForYouRow>()
        fun add(reason: ForYouReason, name: String, candidates: List<MetaPreview>) {
            val items = candidates.filter { it.id !in used }.take(ROW_SIZE)
            if (items.size < minRow) return
            items.forEach { used += it.id }
            rows += ForYouRow(reason, name, items)
        }

        add(ForYouReason.MOVIES, "", ranked.filter { !isSeriesLikeType(it.apiType) })
        add(ForYouReason.SERIES, "", ranked.filter { isSeriesLikeType(it.apiType) })
        anchors.take(MAX_ANCHORS).forEach { anchor ->
            val wanted = anchor.genres.map { canonicalGenre(it).lowercase() }.toSet()
            // Sorting is stable: equally similar titles stay ordered by taste and rating.
            val similar = ranked.map { it to similarity(it, wanted) }.filter { it.second >= MIN_SIMILARITY }
                .sortedByDescending { it.second }.map { it.first }
            add(if (anchor.liked) ForYouReason.LIKED else ForYouReason.WATCHED, anchor.name, similar)
        }
        val genres = favouriteGenres(taste).ifEmpty {
            ranked.flatMap { it.genres }.groupingBy { it.lowercase() }.eachCount().entries
                .sortedByDescending { it.value }.take(MAX_GENRES).map { it.key }
        }
        genres.forEach { genre ->
            val matching = ranked.filter { item -> item.genres.any { it.equals(genre, ignoreCase = true) } }
            val name = matching.firstOrNull()?.genres?.first { it.equals(genre, ignoreCase = true) } ?: return@forEach
            add(ForYouReason.GENRE, name, matching)
        }
        return rows
    }

    /**
     * Titles for the first questions: the best known ones, half films and half series, taking
     * genres in turn so that they do not all look alike.
     */
    fun introTitles(titles: List<MetaPreview>, votes: (MetaPreview) -> Int?): List<MetaPreview> {
        fun known(series: Boolean): List<MetaPreview> {
            val byGenre = byFame(titles.filter { isSeriesLikeType(it.apiType) == series }, votes)
                .take(INTRO_POOL).groupBy { it.genres.firstOrNull().orEmpty() }.values
            return (0 until (byGenre.maxOfOrNull { it.size } ?: 0)).flatMap { turn -> byGenre.mapNotNull { it.getOrNull(turn) } }
        }
        val movies = known(series = false)
        val series = known(series = true)
        return (0 until maxOf(movies.size, series.size)).flatMap { listOfNotNull(movies.getOrNull(it), series.getOrNull(it)) }
    }

    /** What to ask next after [picked]: the closest of the best known titles in [known], which are ordered by fame. */
    fun similarTo(picked: MetaPreview, known: List<MetaPreview>, count: Int): List<MetaPreview> {
        val wanted = picked.genres.map { it.lowercase() }.toSet()
        return known.map { it to similarity(it, wanted) }.filter { it.second >= MIN_SIMILARITY }
            .take(INTRO_POOL).sortedByDescending { it.second }.take(count).map { it.first }
    }

    /** Best known titles first. */
    fun byFame(titles: List<MetaPreview>, votes: (MetaPreview) -> Int?): List<MetaPreview> =
        titles.filter { it.poster != null }.distinctBy { it.imdbId ?: it.id }
            .sortedWith(compareByDescending<MetaPreview> { votes(it) ?: it.voteCount ?: 0 }.thenByDescending { it.imdbRating ?: 0f })

    /** Share of genres in common, from 0 to 1. */
    private fun similarity(item: MetaPreview, wanted: Set<String>): Float {
        val genres = item.genres.map { it.lowercase() }.toSet()
        val all = (genres + wanted).size
        return if (all == 0) 0f else genres.count { it in wanted }.toFloat() / all
    }

    private const val MIN_SIMILARITY = 0.34f
    private const val INTRO_POOL = 60
}
