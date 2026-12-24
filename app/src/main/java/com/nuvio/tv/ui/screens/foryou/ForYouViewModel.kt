package com.nuvio.tv.ui.screens.foryou

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.core.picker.AiAnswer
import com.nuvio.tv.core.picker.ForYouReason
import com.nuvio.tv.core.picker.ForYouRow
import com.nuvio.tv.core.picker.ForYouRows
import com.nuvio.tv.core.picker.GeminiSuggestions
import com.nuvio.tv.core.picker.ImdbVotes
import com.nuvio.tv.core.picker.PickerAnswers
import com.nuvio.tv.core.picker.SuggestionCatalog
import com.nuvio.tv.core.picker.SuggestionSource
import com.nuvio.tv.core.picker.TasteAnchor
import com.nuvio.tv.core.picker.TitlePicker
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.AiSuggestionPreferences
import com.nuvio.tv.data.local.TastePreferences
import com.nuvio.tv.domain.model.AiPick
import com.nuvio.tv.domain.model.AiPicks
import com.nuvio.tv.domain.model.CatalogFilter
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.isSeriesLikeType
import com.nuvio.tv.ui.components.posteroptions.PosterOptionsController
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

enum class AiStatus { OFF, LOADING, READY, NEEDS_VOTES, INVALID_KEY, LIMIT_REACHED, FAILED }

/** Choice of the titles the viewer liked: every pick brings similar ones, until [needed] are picked. */
data class IntroState(
    val shown: List<MetaPreview>,
    val picked: Set<String> = emptySet(),
    val needed: Int = 1,
    val hasMore: Boolean = false
) {
    val missing: Int get() = (needed - picked.size).coerceAtLeast(0)

    companion object {
        const val COLUMNS = 6
    }
}

data class ForYouUiState(
    val loading: Boolean = true,
    /** False until something was watched, saved or voted: suggestions are then just well rated titles. */
    val knowsTaste: Boolean = true,
    val titles: List<MetaPreview> = emptyList(),
    val shownCount: Int = 0,
    val filter: CatalogFilter = CatalogFilter(),
    val rows: List<ForYouRow> = emptyList(),
    /** The page of the AI is open instead of the other suggestions. */
    val aiOpen: Boolean = false,
    val aiRows: List<ForYouRow> = emptyList(),
    val aiStatus: AiStatus = AiStatus.OFF,
    val aiError: String = "",
    /** Why the AI suggests a title, by title id. */
    val aiReasons: Map<String, String> = emptyMap(),
    val intro: IntroState? = null
)

@HiltViewModel
class ForYouViewModel @Inject constructor(
    private val catalog: SuggestionCatalog,
    private val profileManager: ProfileManager,
    private val taste: TastePreferences,
    private val imdbVotes: ImdbVotes,
    private val gemini: GeminiSuggestions,
    private val aiPreferences: AiSuggestionPreferences,
    val posterOptions: PosterOptionsController
) : ViewModel() {

    private data class Loaded(val titles: List<MetaPreview>, val taste: Map<String, Float>, val anchors: List<TasteAnchor>)
    private data class Ai(val status: AiStatus = AiStatus.OFF, val picks: List<AiPick> = emptyList(), val error: String = "")

    private val loaded = MutableStateFlow<Loaded?>(null)
    private val filter = MutableStateFlow(CatalogFilter())
    private val ai = MutableStateFlow(Ai())
    private val aiOpen = MutableStateFlow(false)
    private val intro = MutableStateFlow<IntroState?>(null)
    private var refreshJob: Job? = null
    private var aiJob: Job? = null
    /** Titles for the questions not shown yet: in the order to ask them, and all of them by fame. */
    private var toAsk: List<MetaPreview> = emptyList()
    private var knownTitles: List<MetaPreview> = emptyList()
    private var savingVote: Job? = null
    private val savingWatched = Mutex()

    /** Where the focus was, to go back there from the details of a title; null is the first row. */
    var focusedRow: String? = null
    var focusedItem = 0

    val state: StateFlow<ForYouUiState> = combine(loaded, filter, ai, aiOpen, intro) { data, filter, ai, aiOpen, intro ->
        val (aiSeries, aiMovies) = ai.picks.map { it.item }.partition { isSeriesLikeType(it.apiType) }
        val base = ForYouUiState(
            filter = filter,
            aiOpen = aiOpen,
            aiRows = listOf(ForYouRow(ForYouReason.AI_MOVIES, "", aiMovies), ForYouRow(ForYouReason.AI_SERIES, "", aiSeries))
                .filter { it.items.isNotEmpty() },
            aiStatus = ai.status,
            aiError = ai.error,
            aiReasons = ai.picks.associate { it.item.id to it.reason },
            intro = intro
        )
        if (data == null) return@combine base
        val shown = filter.applyTo(data.titles)
        val rows = ForYouRows.build(shown, data.taste, data.anchors, minRow = if (filter.isActive) 1 else MIN_ROW)
            // Rows are ranked by taste: a chosen order applies inside each of them.
            .map { it.copy(items = filter.applyTo(it.items)) }
        base.copy(
            loading = false,
            knowsTaste = data.taste.isNotEmpty(),
            titles = data.titles,
            shownCount = shown.size,
            rows = rows
        )
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, ForYouUiState())

    val seenIds: StateFlow<Set<String>> =
        catalog.activeSeenIds.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    val hasAiKey: StateFlow<Boolean> = aiPreferences.hasKey.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    init {
        posterOptions.bind(viewModelScope)
        // Runs at once, and again if the viewer switches profile.
        viewModelScope.launch { profileManager.activeProfileId.collect { refresh() } }
    }

    fun setFilter(value: CatalogFilter) {
        filter.value = value
    }

    fun openAi(open: Boolean) {
        focusedRow = null
        focusedItem = 0
        aiOpen.value = open
    }

    fun refreshAi() = suggestWithAi(askNow = true)

    fun refresh() = launchLoading {
        catalog.clear()
        val missing = MIN_EVIDENCE - catalog.evidence().size
        if (missing <= 0 || taste.isIntroSkipped()) {
            loadRows(general = true)
            suggestWithAi(askNow = false)
        } else {
            showIntro(needed = missing)
        }
    }

    /** Chooses more titles, whenever the viewer wants. */
    fun openIntro() = launchLoading { showIntro(needed = 1) }

    fun closeIntro() {
        val state = intro.value ?: return
        launchLoading {
            savingVote?.join()
            if (state.missing > 0) taste.setIntroSkipped()
            // The catalogs just loaded are still good: only the favourite genres are missing.
            loadRows(general = false)
            suggestWithAi(askNow = state.picked.isNotEmpty())
        }
    }

    private fun launchLoading(block: suspend () -> Unit) {
        refreshJob?.cancel()
        aiJob?.cancel()
        loaded.value = null
        intro.value = null
        ai.value = Ai()
        focusedRow = null
        focusedItem = 0
        refreshJob = viewModelScope.launch { block() }
    }

    private suspend fun showIntro(needed: Int) {
        loadCatalogs(generalSources())
        val votes = imdbVotes.load()
        val unseen = unseenTitles()
        toAsk = ForYouRows.introTitles(unseen) { votes?.get(it.imdbId ?: it.id) }
        knownTitles = ForYouRows.byFame(unseen) { votes?.get(it.imdbId ?: it.id) }
        if (toAsk.isEmpty()) {
            // Nothing to choose from, for example without internet: ask again next time.
            loadRows(general = false)
            suggestWithAi(askNow = false)
        } else {
            intro.value = IntroState(shown = toAsk.take(INTRO_PAGE), needed = needed, hasMore = toAsk.size > INTRO_PAGE)
        }
    }

    private fun notShown(titles: List<MetaPreview>, state: IntroState): List<MetaPreview> {
        val shown = state.shown.flatMap { listOfNotNull(it.id, it.imdbId) }.toSet()
        return titles.filter { it.id !in shown && it.imdbId !in shown }
    }

    fun showMoreTitles() = intro.update { state ->
        if (state == null) return@update null
        val left = notShown(toAsk, state)
        state.copy(shown = state.shown + left.take(INTRO_PAGE), hasMore = left.size > INTRO_PAGE)
    }

    /** A picked title is saved as seen and liked, and brings similar ones; picking it again undoes that. */
    fun pick(item: MetaPreview) {
        val state = intro.value ?: return
        val picked = item.id !in state.picked
        intro.value = if (picked) {
            val similar = ForYouRows.similarTo(item, notShown(knownTitles, state), IntroState.COLUMNS)
            // Whole rows below the picked one: nothing moves under the cursor.
            val row = state.shown.indexOfFirst { it.id == item.id } / IntroState.COLUMNS
            val at = ((row + 1) * IntroState.COLUMNS).coerceAtMost(state.shown.size)
            state.copy(shown = state.shown.take(at) + similar + state.shown.drop(at), picked = state.picked + item.id)
        } else {
            state.copy(picked = state.picked - item.id)
        }
        val profileId = profileManager.activeProfileId.value
        savingVote = viewModelScope.launch { taste.set(item, if (picked) true else null) }
        viewModelScope.launch {
            // Series need their episodes, which takes a while. One at a time and in order, or a quick
            // second press could be saved before the first.
            savingWatched.withLock {
                if (profileManager.activeProfileId.value == profileId) posterOptions.setWatched(item, picked)
            }
        }
        if (picked) viewModelScope.launch { learnMoreLike(item) }
    }

    /** Asks the catalogs for the genres of a pick, so that the next ones have more to choose from. */
    private suspend fun learnMoreLike(item: MetaPreview) {
        if (item.genres.isEmpty()) return
        val sources = catalog.sourcesFor(PickerAnswers(genres = item.genres.toSet())).take(SuggestionCatalog.PARALLEL_REQUESTS)
        loadCatalogs(sources)
        val votes = imdbVotes.load()
        knownTitles = ForYouRows.byFame(unseenTitles()) { votes?.get(it.imdbId ?: it.id) }
    }

    private suspend fun generalSources() =
        catalog.sourcesFor(PickerAnswers(series = false)).take(SOURCES_PER_GROUP) +
            catalog.sourcesFor(PickerAnswers(series = true)).take(SOURCES_PER_GROUP)

    private suspend fun loadCatalogs(sources: List<SuggestionSource>) {
        withTimeoutOrNull(LOAD_TIMEOUT_MS) {
            sources.distinct().shuffled().chunked(SuggestionCatalog.PARALLEL_REQUESTS).forEach { catalog.load(it) }
        }
    }

    private suspend fun unseenTitles(): List<MetaPreview> {
        val seen = catalog.seenIds()
        return catalog.titles().filter { it.id !in seen && it.imdbId !in seen }
            // The same title may come with its IMDb id from one catalog and without it from another.
            .distinctBy { it.imdbId ?: it.id }.distinctBy { it.id }
    }

    private suspend fun loadRows(general: Boolean) {
        val weights = TitlePicker.tasteWeights(catalog.tasteSignals())
        val favourites = ForYouRows.favouriteGenres(weights).toSet()
        val favouriteSources = if (favourites.isEmpty()) emptyList() else {
            catalog.sourcesFor(PickerAnswers(genres = favourites)).take(SOURCES_PER_GROUP)
        }
        loadCatalogs(favouriteSources + if (general) generalSources() else emptyList())
        loaded.value = Loaded(unseenTitles(), weights, catalog.anchors())
    }

    /** Shows the saved suggestions, and asks for new ones every week or when [askNow] is set. */
    private fun suggestWithAi(askNow: Boolean) {
        aiJob?.cancel()
        aiJob = viewModelScope.launch {
            val key = aiPreferences.getKey()
            if (key.isBlank()) {
                ai.value = Ai()
                return@launch
            }
            val profileId = profileManager.activeProfileId.value
            val saved = aiPreferences.getPicks(profileId)
            val seen = catalog.seenIds()
            fun List<AiPick>.unseen() = filter { it.item.id !in seen && it.item.imdbId !in seen }
            val old = saved?.picks.orEmpty().unseen()
            val isFresh = saved != null && System.currentTimeMillis() - saved.savedAt < MAX_AGE_MS
            if (isFresh && !askNow) {
                ai.value = Ai(AiStatus.READY, old)
                return@launch
            }
            val evidence = catalog.evidence()
            if (evidence.size < MIN_EVIDENCE) {
                ai.value = Ai(AiStatus.NEEDS_VOTES, old)
                return@launch
            }
            ai.value = Ai(AiStatus.LOADING, old)
            ai.value = when (val answer = gemini.suggest(key, evidence, Locale.getDefault().getDisplayLanguage(Locale.ENGLISH))) {
                is AiAnswer.Ideas -> {
                    val found = answer.ideas.chunked(SuggestionCatalog.PARALLEL_REQUESTS).flatMap { batch ->
                        coroutineScope {
                            batch.map { idea -> async { catalog.find(idea)?.let { AiPick(it, idea.reason) } } }.awaitAll()
                        }
                    }.filterNotNull().distinctBy { it.item.id }.unseen()
                    if (found.isNotEmpty()) {
                        aiPreferences.setPicks(profileId, AiPicks(System.currentTimeMillis(), found))
                        Ai(AiStatus.READY, found)
                    } else {
                        Ai(AiStatus.FAILED, old, "0/${answer.ideas.size}")
                    }
                }
                AiAnswer.InvalidKey -> Ai(AiStatus.INVALID_KEY, old)
                AiAnswer.LimitReached -> Ai(AiStatus.LIMIT_REACHED, old)
                is AiAnswer.Failed -> Ai(AiStatus.FAILED, old, answer.detail)
            }
        }
    }

    /** [onResult] gets true when the key works, false when Google refuses it, null without an answer. */
    fun saveAiKey(key: String, onResult: (Boolean?) -> Unit) {
        viewModelScope.launch {
            val accepted = gemini.accepts(key.trim())
            if (accepted == true) {
                aiPreferences.setKey(key)
                suggestWithAi(askNow = true)
            }
            onResult(accepted)
        }
    }

    fun removeAiKey() {
        viewModelScope.launch {
            aiPreferences.setKey("")
            suggestWithAi(askNow = false)
        }
    }

    private companion object {
        const val MIN_ROW = 4
        const val MIN_EVIDENCE = 5
        const val INTRO_PAGE = 24
        const val SOURCES_PER_GROUP = 10
        const val LOAD_TIMEOUT_MS = 20_000L
        val MAX_AGE_MS = TimeUnit.DAYS.toMillis(7)
    }
}
