package com.nuvio.tv.core.picker

import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.poster.CustomPosterScreen
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.CollectionsDataStore
import com.nuvio.tv.data.local.LibraryPreferences
import com.nuvio.tv.data.local.TastePreferences
import com.nuvio.tv.data.local.WatchProgressPreferences
import com.nuvio.tv.data.local.WatchedItemsPreferences
import com.nuvio.tv.domain.model.Addon
import com.nuvio.tv.domain.model.AddonCatalogCollectionSource
import com.nuvio.tv.domain.model.CatalogDescriptor
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.TasteMark
import com.nuvio.tv.domain.model.enabledAddons
import com.nuvio.tv.domain.model.findCollectionCatalog
import com.nuvio.tv.domain.model.isHomeRequestEligible
import com.nuvio.tv.domain.model.isSeriesLikeType
import com.nuvio.tv.domain.model.releaseYear
import com.nuvio.tv.domain.model.skipStep
import com.nuvio.tv.domain.model.supportsExtra
import com.nuvio.tv.domain.repository.AddonRepository
import com.nuvio.tv.domain.repository.CatalogRepository
import com.nuvio.tv.domain.repository.MetaRepository
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

data class SuggestionSource(val addon: Addon, val catalog: CatalogDescriptor, val genre: String?)

/** What "Scegli tu" and "Per te" choose from: titles of the viewer's catalogs, and what is known of their taste. */
class SuggestionCatalog @Inject constructor(
    private val collectionsDataStore: CollectionsDataStore,
    private val addonRepository: AddonRepository,
    private val catalogRepository: CatalogRepository,
    private val metaRepository: MetaRepository,
    private val profileManager: ProfileManager,
    private val watchedItems: WatchedItemsPreferences,
    private val watchProgress: WatchProgressPreferences,
    private val library: LibraryPreferences,
    private val taste: TastePreferences
) {
    private val loaded = LinkedHashMap<SuggestionSource, List<MetaPreview>>()

    /** Like [seenIds] but live and for the active profile only: ticks the titles marked while on screen. */
    val activeSeenIds: Flow<Set<String>> = combine(
        watchedItems.allItems, watchProgress.allRawProgress, taste.marks
    ) { items, progress, marks ->
        buildSet {
            items.forEach { add(it.contentId) }
            progress.filter { it.isCompleted() }.forEach { add(it.contentId) }
            marks.forEach { add(it.id); it.imdbId?.let { imdbId -> add(imdbId) } }
        }
    }

    fun clear() = loaded.clear()

    fun titles(): List<MetaPreview> = loaded.values.flatten()

    fun isLoaded(source: SuggestionSource): Boolean = source in loaded

    private fun profileIds(): Set<Int> =
        TitlePicker.relatedProfileIds(profileManager.activeProfileId.value, profileManager.profiles.value)

    suspend fun load(batch: List<SuggestionSource>) = coroutineScope {
        batch.filter { it !in loaded }.map { source -> async { source to fetch(source) } }.awaitAll()
            .forEach { (source, items) -> loaded[source] = items }
    }

    /** Titles to explain a suggestion with: the last liked ones, then the last watched ones. */
    suspend fun anchors(): List<TasteAnchor> {
        val liked = mutableListOf<TasteAnchor>()
        val watched = mutableListOf<Pair<Long, TasteAnchor>>()
        profileIds().forEach { id ->
            val genres = watchedGenres(id)
            val marks = taste.getMarks(id)
            val marked = marks.flatMap { listOfNotNull(it.id, it.imdbId) }.toSet()
            marks.asReversed().filter { it.liked }.mapTo(liked) { TasteAnchor(it.name, it.genresFrom(genres), liked = true) }
            val history = watchedItems.getAllItems(id).map { Triple(it.contentId, it.title, it.watchedAt) } +
                watchProgress.getAllRawEntries(id).values.filter { it.isCompleted() }.map { Triple(it.contentId, it.name, it.lastWatched) }
            history.filter { it.first !in marked }.sortedByDescending { it.third }.distinctBy { it.first }
                .mapTo(watched) { (contentId, name, at) -> at to TasteAnchor(name, genres[contentId].orEmpty(), liked = false) }
        }
        return (liked.take(2) + watched.sortedByDescending { it.first }.map { it.second } + liked.drop(2))
            .filter { it.name.isNotBlank() && it.genres.isNotEmpty() }.distinctBy { it.name }
    }

    /** "Continue watching" may not know the genres of a title: the history lookup does. */
    private fun TasteMark.genresFrom(watched: Map<String, List<String>>): List<String> =
        genres.ifEmpty { watched[id] ?: imdbId?.let { watched[it] }.orEmpty() }

    /** Catalogs of the viewer's folders, or every catalog when there are no folders. */
    suspend fun sources(): List<SuggestionSource> {
        val addons = addonRepository.getInstalledAddons().first().enabledAddons()
        val fromFolders = collectionsDataStore.collections.first()
            .flatMap { it.folders }.flatMap { it.sources }.filterIsInstance<AddonCatalogCollectionSource>()
            .mapNotNull { source ->
                val addon = addons.find { it.id == source.addonId } ?: return@mapNotNull null
                val catalog = addon.catalogs.findCollectionCatalog(source.type, source.catalogId) ?: return@mapNotNull null
                SuggestionSource(addon, catalog, source.genre?.takeIf { it.isNotBlank() && !it.equals("None", ignoreCase = true) })
            }.distinct()
        return fromFolders.ifEmpty {
            addons.flatMap { addon ->
                addon.catalogs.filter { it.isHomeRequestEligible() && !it.isSearchOnlyCatalog() }.map { SuggestionSource(addon, it, null) }
            }
        }
    }

    /** Asks catalogs that support it for the chosen genres, instead of hoping to meet them. */
    suspend fun sourcesFor(answers: PickerAnswers): List<SuggestionSource> {
        val ofType = sources().filter { answers.series == null || isSeriesLikeType(it.catalog.apiType) == answers.series }.shuffled()
        if (answers.genres.isEmpty()) return ofType
        val byGenre = ofType.filter { it.genre == null }.flatMap { source ->
            val options = source.catalog.extra.firstOrNull { it.name.equals("genre", ignoreCase = true) }?.options.orEmpty()
            options.filter { option -> answers.genres.any { it.equals(canonicalGenre(option), ignoreCase = true) } }.map { source.copy(genre = it) }
        }
        return byGenre.shuffled() + ofType
    }

    private suspend fun fetch(source: SuggestionSource, search: String? = null): List<MetaPreview> = try {
        val result = catalogRepository.getCatalog(
            addonBaseUrl = source.addon.baseUrl,
            addonId = source.addon.id,
            addonName = source.addon.displayName,
            catalogId = source.catalog.id,
            catalogName = source.catalog.name,
            type = source.catalog.apiType,
            skipStep = source.catalog.skipStep(),
            extraArgs = listOfNotNull(source.genre?.let { "genre" to it }, search?.let { "search" to it }).toMap(),
            supportsSkip = source.catalog.supportsExtra("skip"),
            posterScreen = CustomPosterScreen.COLLECTIONS
        ).first { it !is NetworkResult.Loading }
        (result as? NetworkResult.Success)?.data?.items.orEmpty()
            .map { it.copy(genres = it.genres.map(::canonicalGenre).distinct()) }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        emptyList()
    }

    /** Looks for the catalog entry of a title suggested by the AI; null when no addon knows it. */
    suspend fun find(idea: AiIdea): MetaPreview? {
        val searchable = addonRepository.getInstalledAddons().first().enabledAddons().flatMap { addon ->
            addon.catalogs.filter { it.supportsExtra("search") && isSeriesLikeType(it.apiType) == idea.series }
                .map { SuggestionSource(addon, it, null) }
        }.take(MAX_SEARCHES)
        for (name in listOf(idea.title, idea.originalTitle).distinct()) {
            for (source in searchable) {
                fetch(source, search = name).firstOrNull { idea.isNamed(it.name, it.releaseYear()) }?.let { return it }
            }
        }
        return null
    }

    /** Names only: this is what leaves the TV when the viewer turned the AI on. */
    suspend fun evidence(): TasteEvidence {
        val marks = profileIds().flatMap { taste.getMarks(it) }
        val marked = marks.flatMap { listOfNotNull(it.id, it.imdbId) }.toSet()
        val watched = profileIds().flatMap { id ->
            watchedItems.getAllItems(id).map { Triple(it.contentId, it.title, it.watchedAt) } +
                watchProgress.getAllRawEntries(id).values.filter { it.isCompleted() }.map { Triple(it.contentId, it.name, it.lastWatched) }
        }.filter { it.first !in marked }.sortedByDescending { it.third }.distinctBy { it.first }
        fun List<String>.latest() = filter { it.isNotBlank() }.distinct().take(MAX_NAMES)
        return TasteEvidence(
            liked = marks.asReversed().filter { it.liked }.map { it.name }.latest(),
            disliked = marks.asReversed().filter { !it.liked }.map { it.name }.latest(),
            watched = watched.map { it.second }.latest()
        )
    }

    /** Ids of every title watched to the end, marked as watched or voted. */
    suspend fun seenIds(): Set<String?> = buildSet {
        profileIds().forEach { id ->
            watchedItems.getAllItems(id).forEach { add(it.contentId) }
            watchProgress.getAllRawEntries(id).values.filter { it.isCompleted() }.forEach { add(it.contentId) }
            taste.getMarks(id).forEach { add(it.id); it.imdbId?.let { imdbId -> add(imdbId) } }
        }
    }

    suspend fun tasteSignals(): List<TasteSignal> = profileIds().flatMap { id ->
        val marks = taste.getMarks(id)
        val marked = marks.flatMap { listOfNotNull(it.id, it.imdbId) }.toSet()
        val watched = watchedGenres(id)
        marks.map { TasteSignal(it.genresFrom(watched), if (it.liked) TitlePicker.LIKED else TitlePicker.DISLIKED) } +
            library.getAllItems(id).filter { it.id !in marked }.map { TasteSignal(it.genres, TitlePicker.SAVED) } +
            watched.filterKeys { it !in marked }.values.map { TasteSignal(it, TitlePicker.WATCHED) }
    }

    /** History entries carry no genres: look up the most recent ones once and remember them. */
    private suspend fun watchedGenres(profileId: Int): Map<String, List<String>> = coroutineScope {
        val known = taste.getWatchedGenres(profileId)
        val history = watchedItems.getAllItems(profileId).map { Triple(it.contentId, it.contentType, it.watchedAt) } +
            watchProgress.getAllRawEntries(profileId).values.filter { it.isCompleted() }.map { Triple(it.contentId, it.contentType, it.lastWatched) }
        val missing = history.sortedByDescending { it.third }.distinctBy { it.first }.filter { it.first !in known }.take(GENRE_LOOKUPS)
        val found = HashMap<String, List<String>>()
        withTimeoutOrNull(GENRE_LOOKUP_TIMEOUT_MS) {
            missing.chunked(PARALLEL_REQUESTS).forEach { batch ->
                batch.map { (id, type, _) ->
                    async {
                        val meta = runCatching {
                            metaRepository.getMetaFromAllAddons(type = type, id = id).first { it !is NetworkResult.Loading }
                        }.getOrNull()
                        id to (meta as? NetworkResult.Success)?.data?.genres.orEmpty()
                    }
                }.awaitAll().forEach { (id, genres) -> if (genres.isNotEmpty()) found[id] = genres }
            }
        }
        taste.addWatchedGenres(profileId, found)
        known + found
    }

    companion object {
        const val PARALLEL_REQUESTS = 6
        private const val MAX_SEARCHES = 3
        private const val MAX_NAMES = 80
        private const val GENRE_LOOKUPS = 24
        private const val GENRE_LOOKUP_TIMEOUT_MS = 8_000L
    }
}
