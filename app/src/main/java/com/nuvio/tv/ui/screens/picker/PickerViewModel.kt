package com.nuvio.tv.ui.screens.picker

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.picker.ImdbVotes
import com.nuvio.tv.core.picker.PickerAnswers
import com.nuvio.tv.core.picker.PickerSuggestion
import com.nuvio.tv.core.picker.TasteSignal
import com.nuvio.tv.core.picker.TitlePicker
import com.nuvio.tv.core.picker.canonicalGenre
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
import com.nuvio.tv.domain.model.skipStep
import com.nuvio.tv.domain.model.supportsExtra
import com.nuvio.tv.domain.repository.AddonRepository
import com.nuvio.tv.domain.repository.CatalogRepository
import com.nuvio.tv.domain.repository.MetaRepository
import com.nuvio.tv.ui.components.posteroptions.PosterOptionsController
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

enum class PickerQuestion { TYPE, GENRES, YEAR_FROM, YEAR_TO, RATING, DURATION, MOST_VOTED }

sealed interface PickerStep {
    data object Start : PickerStep
    data class Question(val question: PickerQuestion) : PickerStep
    data object Searching : PickerStep
    data class Result(val suggestions: List<PickerSuggestion>) : PickerStep
}

data class PickerUiState(
    val step: PickerStep = PickerStep.Start,
    val answers: PickerAnswers = PickerAnswers(),
    val genres: List<String> = emptyList()
)

@HiltViewModel
class PickerViewModel @Inject constructor(
    private val collectionsDataStore: CollectionsDataStore,
    private val addonRepository: AddonRepository,
    private val catalogRepository: CatalogRepository,
    private val metaRepository: MetaRepository,
    private val profileManager: ProfileManager,
    private val watchedItems: WatchedItemsPreferences,
    private val watchProgress: WatchProgressPreferences,
    private val library: LibraryPreferences,
    private val taste: TastePreferences,
    private val imdbVotes: ImdbVotes,
    val posterOptions: PosterOptionsController
) : ViewModel() {

    private data class Source(val addon: Addon, val catalog: CatalogDescriptor, val genre: String?)

    private val _state = MutableStateFlow(PickerUiState())
    val state: StateFlow<PickerUiState> = _state.asStateFlow()

    private val loaded = LinkedHashMap<Source, List<MetaPreview>>()
    private val alreadyShown = mutableSetOf<String>()
    private var searchJob: Job? = null
    private val warmUp: Job

    init {
        posterOptions.bind(viewModelScope)
        viewModelScope.launch { imdbVotes.load() }
        // Fills the genre question and gives the first search a head start.
        warmUp = viewModelScope.launch {
            sources().shuffled().take(WARM_UP_SOURCES).chunked(PARALLEL_REQUESTS).forEach { load(it) }
        }
    }

    /** "Scegli tu" on the first screen: no questions at all. */
    fun surpriseMe() {
        _state.update { it.copy(answers = PickerAnswers()) }
        search()
    }

    fun startQuestions() = _state.update {
        it.copy(step = PickerStep.Question(PickerQuestion.TYPE), answers = PickerAnswers())
    }

    fun toggleGenre(genre: String) = _state.update {
        val genres = it.answers.genres
        it.copy(answers = it.answers.copy(genres = if (genre in genres) genres - genre else genres + genre))
    }

    /** Stores the answer of the current question and moves on; [answers] unchanged means skipped. */
    fun answer(answers: PickerAnswers) {
        val current = (_state.value.step as? PickerStep.Question)?.question ?: return
        val next = questionsFor(answers).firstOrNull { it > current }
        _state.update { it.copy(answers = answers, step = next?.let { q -> PickerStep.Question(q) } ?: it.step) }
        if (next == null) search()
    }

    /** Returns false when there is nothing to go back to. */
    fun back(): Boolean {
        val state = _state.value
        if (state.step == PickerStep.Start) return false
        searchJob?.cancel()
        val previous = (state.step as? PickerStep.Question)?.let { step ->
            questionsFor(state.answers).lastOrNull { it < step.question }
        }
        _state.update { it.copy(step = previous?.let { q -> PickerStep.Question(q) } ?: PickerStep.Start) }
        return true
    }

    fun search() {
        searchJob?.cancel()
        _state.update { it.copy(step = PickerStep.Searching) }
        searchJob = viewModelScope.launch {
            warmUp.join()
            val answers = _state.value.answers
            val profileIds = TitlePicker.relatedProfileIds(profileManager.activeProfileId.value, profileManager.profiles.value)
            val seen = seenIds(profileIds)
            fun available() = loaded.values.flatten().filter { item ->
                item.id !in seen && item.imdbId !in seen && item.id !in alreadyShown && TitlePicker.matches(item, answers)
            }
            withTimeoutOrNull(SEARCH_TIMEOUT_MS) {
                val remaining = sourcesFor(answers).filter { it !in loaded }
                for (batch in remaining.chunked(PARALLEL_REQUESTS)) {
                    if (available().distinctBy { it.id }.size >= ENOUGH_CANDIDATES) break
                    load(batch)
                }
            }
            val votes = if (answers.mostVoted) imdbVotes.load() else null
            val suggestions = TitlePicker.pick(
                candidates = available(),
                answers = answers,
                taste = TitlePicker.tasteWeights(tasteSignals(profileIds)),
                votes = { item -> votes?.get(item.imdbId ?: item.id) }
            )
            suggestions.forEach { alreadyShown += it.item.id }
            _state.update { it.copy(step = PickerStep.Result(suggestions)) }
        }
    }

    private fun questionsFor(answers: PickerAnswers) =
        PickerQuestion.entries.filter { it != PickerQuestion.DURATION || answers.series != true }

    /** Catalogs of the viewer's folders, or every catalog when there are no folders. */
    private suspend fun sources(): List<Source> {
        val addons = addonRepository.getInstalledAddons().first().enabledAddons()
        val fromFolders = collectionsDataStore.collections.first()
            .flatMap { it.folders }.flatMap { it.sources }.filterIsInstance<AddonCatalogCollectionSource>()
            .mapNotNull { source ->
                val addon = addons.find { it.id == source.addonId } ?: return@mapNotNull null
                val catalog = addon.catalogs.findCollectionCatalog(source.type, source.catalogId) ?: return@mapNotNull null
                Source(addon, catalog, source.genre?.takeIf { it.isNotBlank() && !it.equals("None", ignoreCase = true) })
            }.distinct()
        return fromFolders.ifEmpty {
            addons.flatMap { addon ->
                addon.catalogs.filter { it.isHomeRequestEligible() && !it.isSearchOnlyCatalog() }.map { Source(addon, it, null) }
            }
        }
    }

    /** Asks catalogs that support it for the chosen genres, instead of hoping to meet them. */
    private suspend fun sourcesFor(answers: PickerAnswers): List<Source> {
        val ofType = sources().filter { answers.series == null || isSeriesLikeType(it.catalog.apiType) == answers.series }.shuffled()
        if (answers.genres.isEmpty()) return ofType
        val byGenre = ofType.filter { it.genre == null }.flatMap { source ->
            val options = source.catalog.extra.firstOrNull { it.name.equals("genre", ignoreCase = true) }?.options.orEmpty()
            options.filter { option -> answers.genres.any { it.equals(canonicalGenre(option), ignoreCase = true) } }.map { source.copy(genre = it) }
        }
        return byGenre.shuffled() + ofType
    }

    private suspend fun load(batch: List<Source>) = coroutineScope {
        batch.filter { it !in loaded }.map { source -> async { source to fetch(source) } }.awaitAll()
            .forEach { (source, items) -> loaded[source] = items }
        _state.update { state ->
            state.copy(genres = loaded.values.flatten().flatMap { it.genres }.groupingBy { it }.eachCount()
                .filterValues { it >= MIN_TITLES_PER_GENRE }.keys.sorted())
        }
    }

    private suspend fun fetch(source: Source): List<MetaPreview> = try {
        val result = catalogRepository.getCatalog(
            addonBaseUrl = source.addon.baseUrl,
            addonId = source.addon.id,
            addonName = source.addon.displayName,
            catalogId = source.catalog.id,
            catalogName = source.catalog.name,
            type = source.catalog.apiType,
            skipStep = source.catalog.skipStep(),
            extraArgs = source.genre?.let { mapOf("genre" to it) } ?: emptyMap(),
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

    private suspend fun seenIds(profileIds: Set<Int>): Set<String?> = buildSet {
        profileIds.forEach { id ->
            watchedItems.getAllItems(id).forEach { add(it.contentId) }
            watchProgress.getAllRawEntries(id).values.filter { it.isCompleted() }.forEach { add(it.contentId) }
            taste.getMarks(id).forEach { add(it.id); it.imdbId?.let { imdbId -> add(imdbId) } }
        }
    }

    private suspend fun tasteSignals(profileIds: Set<Int>): List<TasteSignal> = profileIds.flatMap { id ->
        val marks = taste.getMarks(id)
        val marked = marks.flatMap { listOfNotNull(it.id, it.imdbId) }.toSet()
        val watched = watchedGenres(id)
        // "Continue watching" may not know the genres of a title: the history lookup does.
        fun genresOf(mark: TasteMark) = mark.genres.ifEmpty { watched[mark.id] ?: mark.imdbId?.let { imdbId -> watched[imdbId] }.orEmpty() }
        marks.map { TasteSignal(genresOf(it), if (it.liked) TitlePicker.LIKED else TitlePicker.DISLIKED) } +
            library.getAllItems(id).filter { it.id !in marked }.map { TasteSignal(it.genres, TitlePicker.SAVED) } +
            watched.filterKeys { it !in marked }.values.map { TasteSignal(it, TitlePicker.WATCHED) }
    }

    /** History entries carry no genres: look up the most recent ones once and remember them. */
    private suspend fun watchedGenres(profileId: Int): Map<String, List<String>> {
        val known = taste.getWatchedGenres(profileId)
        val history = watchedItems.getAllItems(profileId).map { Triple(it.contentId, it.contentType, it.watchedAt) } +
            watchProgress.getAllRawEntries(profileId).values.filter { it.isCompleted() }.map { Triple(it.contentId, it.contentType, it.lastWatched) }
        val missing = history.sortedByDescending { it.third }.distinctBy { it.first }.filter { it.first !in known }.take(GENRE_LOOKUPS)
        val found = HashMap<String, List<String>>()
        withTimeoutOrNull(GENRE_LOOKUP_TIMEOUT_MS) {
            missing.chunked(PARALLEL_REQUESTS).forEach { batch ->
                batch.map { (id, type, _) ->
                    viewModelScope.async {
                        val meta = runCatching {
                            metaRepository.getMetaFromAllAddons(type = type, id = id).first { it !is NetworkResult.Loading }
                        }.getOrNull()
                        id to (meta as? NetworkResult.Success)?.data?.genres.orEmpty()
                    }
                }.awaitAll().forEach { (id, genres) -> if (genres.isNotEmpty()) found[id] = genres }
            }
        }
        taste.addWatchedGenres(profileId, found)
        return known + found
    }

    private companion object {
        const val WARM_UP_SOURCES = 12
        const val PARALLEL_REQUESTS = 6
        const val ENOUGH_CANDIDATES = 60
        const val MIN_TITLES_PER_GENRE = 2
        const val SEARCH_TIMEOUT_MS = 20_000L
        const val GENRE_LOOKUPS = 24
        const val GENRE_LOOKUP_TIMEOUT_MS = 8_000L
    }
}
