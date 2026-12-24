package com.nuvio.tv.core.picker

import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.UserProfile
import com.nuvio.tv.domain.model.isSeriesLikeType
import com.nuvio.tv.domain.model.releaseYear
import kotlin.math.abs
import kotlin.random.Random

/** Answers of the "Scegli tu" questions; a null or empty answer is not considered. */
data class PickerAnswers(
    val series: Boolean? = null,
    val genres: Set<String> = emptySet(),
    val yearFrom: Int? = null,
    val yearTo: Int? = null,
    val minRating: Float? = null,
    val maxMinutes: Int? = null,
    val mostVoted: Boolean = false
)

/** Something known about the viewer: a liked, disliked, saved or watched title. */
data class TasteSignal(val genres: List<String>, val weight: Float)

data class PickerSuggestion(val item: MetaPreview, val matchingGenres: List<String>)

object TitlePicker {
    const val LIKED = 3f
    const val DISLIKED = -3f
    const val SAVED = 1f
    const val WATCHED = 1f

    /** Preference per lowercase genre, scaled so that the strongest one is 1 or -1. */
    fun tasteWeights(signals: List<TasteSignal>): Map<String, Float> {
        val totals = HashMap<String, Float>()
        signals.forEach { signal ->
            signal.genres.forEach { genre ->
                val key = canonicalGenre(genre).lowercase()
                totals[key] = (totals[key] ?: 0f) + signal.weight / signal.genres.size
            }
        }
        val strongest = totals.values.maxOfOrNull { abs(it) }?.takeIf { it > 0f } ?: return emptyMap()
        return totals.mapValues { it.value / strongest }
    }

    fun matches(item: MetaPreview, answers: PickerAnswers): Boolean {
        val isSeries = isSeriesLikeType(item.apiType)
        if (answers.series != null && isSeries != answers.series) return false
        if (answers.genres.isNotEmpty() && item.genres.none { genre -> answers.genres.any { it.equals(genre, true) } }) return false
        if (answers.yearFrom != null || answers.yearTo != null) {
            val year = item.releaseYear() ?: return false
            if (answers.yearFrom != null && year < answers.yearFrom) return false
            if (answers.yearTo != null && year > answers.yearTo) return false
        }
        if (answers.minRating != null && (item.imdbRating ?: return false) < answers.minRating) return false
        // Episode length says nothing about a series, so the limit only concerns movies.
        if (answers.maxMinutes != null && !isSeries && (item.runtimeMinutes() ?: return false) > answers.maxMinutes) return false
        return true
    }

    /**
     * Draws [count] titles at random, favouring the viewer's genres and good ratings.
     * "Most voted" first narrows the choice to the third with the most votes; without vote
     * counts it falls back to the best rated third.
     */
    fun pick(
        candidates: List<MetaPreview>,
        answers: PickerAnswers,
        taste: Map<String, Float>,
        votes: (MetaPreview) -> Int?,
        random: Random = Random.Default,
        count: Int = 3
    ): List<PickerSuggestion> {
        val matching = candidates.distinctBy { it.imdbId ?: it.id }.filter { matches(it, answers) }
        val pool = if (answers.mostVoted) mostVoted(matching, votes, count) else matching
        val remaining = pool.map { it to score(it, taste) }.toMutableList()
        return List(minOf(count, remaining.size)) {
            var ticket = random.nextFloat() * remaining.sumOf { it.second.toDouble() }.toFloat()
            val index = remaining.indexOfFirst { ticket -= it.second; ticket <= 0f }.takeIf { it >= 0 } ?: remaining.lastIndex
            val item = remaining.removeAt(index).first
            PickerSuggestion(item, item.genres.filter { taste.of(it) >= 0.3f }.take(2))
        }
    }

    private fun mostVoted(items: List<MetaPreview>, votes: (MetaPreview) -> Int?, count: Int): List<MetaPreview> {
        val withVotes = items.mapNotNull { item -> votes(item)?.let { item to it } }
        val sorted = if (withVotes.isNotEmpty()) {
            withVotes.sortedByDescending { it.second }.map { it.first }
        } else {
            items.sortedByDescending { it.imdbRating ?: 0f }
        }
        return sorted.take(maxOf(sorted.size / 3, count * 3))
    }

    private fun Map<String, Float>.of(genre: String): Float = this[canonicalGenre(genre).lowercase()] ?: 0f

    internal fun score(item: MetaPreview, taste: Map<String, Float>): Float {
        val affinity = item.genres.map { taste.of(it) }.takeIf { it.isNotEmpty() }?.average()?.toFloat() ?: 0f
        val quality = ((item.imdbRating ?: 5f) - 5f) / 5f
        return (1f + 3f * affinity + quality).coerceAtLeast(0.1f).let { it * it }
    }

    /**
     * Profiles whose history counts for [active]. A profile named after others ("Andrea & Anna")
     * is a shared one: it uses the history of both, and what is watched there counts for each.
     */
    fun relatedProfileIds(active: Int, profiles: List<UserProfile>): Set<Int> {
        val me = profiles.firstOrNull { it.id == active } ?: return setOf(active)
        fun members(profile: UserProfile): List<Int> {
            val names = profile.name.split("&").map { it.trim().lowercase() }.filter { it.isNotEmpty() }
            if (names.size < 2) return emptyList()
            return profiles.filter { it.id != profile.id && it.name.trim().lowercase() in names }.map { it.id }
        }
        return setOf(active) + members(me) + profiles.filter { active in members(it) }.map { it.id }
    }
}

private val GENRE_ALIASES = mapOf(
    "Azione" to listOf("action", "action & adventure", "azione & avventura"),
    "Avventura" to listOf("adventure"),
    "Animazione" to listOf("animation"),
    "Bambini" to listOf("children", "kids"),
    "Biografia" to listOf("biography"),
    "Commedia" to listOf("comedy"),
    "Documentario" to listOf("documentary"),
    "Dramma" to listOf("drama"),
    "Famiglia" to listOf("family"),
    "Fantascienza" to listOf("sci-fi", "science fiction", "sci-fi & fantasy"),
    "Guerra" to listOf("war", "war & politics"),
    "Mistero" to listOf("mystery"),
    "Musica" to listOf("music", "musical"),
    "Romantico" to listOf("romance"),
    "Storia" to listOf("history"),
    "Soprannaturale" to listOf("supernatural"),
    "Thriller" to listOf("suspense")
).flatMap { (name, aliases) -> aliases.map { it to name } }.toMap()

/** Catalogs mix English and Italian names of the same genre: use one of them everywhere. */
fun canonicalGenre(genre: String): String = genre.trim().let { GENRE_ALIASES[it.lowercase()] ?: it }

private val HOURS = Regex("""(\d+)\s*h""", RegexOption.IGNORE_CASE)
private val MINUTES = Regex("""(\d+)\s*(?:m|$)""", RegexOption.IGNORE_CASE)

/** Reads "1h 53min", "2h" and "113 min". */
fun MetaPreview.runtimeMinutes(): Int? {
    val text = runtime?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val hours = HOURS.find(text)?.groupValues?.get(1)?.toIntOrNull()
    val minutes = MINUTES.find(text)?.groupValues?.get(1)?.toIntOrNull()
    if (hours == null && minutes == null) return null
    return (hours ?: 0) * 60 + (minutes ?: 0)
}
