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
import kotlinx.coroutines.withTimeoutOrNull

enum class AiStatus { OFF, LOADING, READY, NEEDS_VOTES, INVALID_KEY, LIMIT_REACHED, FAILED }

/** First questions: titles to vote, one page at a time. */
data class IntroState(val titles: List<MetaPreview>, val page: Int = 0, val votes: Map<String, Boolean> = emptyMap()) {
    val shown: List<MetaPreview> get() = titles.drop(page * PAGE).take(PAGE)
    val hasMore: Boolean get() = titles.size > (page + 1) * PAGE

    private companion object {
        const val PAGE = 24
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
    val aiStatus: AiStatus = AiStatus.OFF,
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
    private data class Ai(val status: AiStatus = AiStatus.OFF, val picks: List<AiPick> = emptyList())

    private val loaded = MutableStateFlow<Loaded?>(null)
    private val filter = MutableStateFlow(CatalogFilter())
    private val ai = MutableStateFlow(Ai())
    private val intro = MutableStateFlow<IntroState?>(null)
    private var refreshJob: Job? = null
    private var aiJob: Job? = null

    /** Where the focus was, to go back there from the details of a title; null is the first row. */
    var focusedRow: String? = null
    var focusedItem = 0

    val state: StateFlow<ForYouUiState> = combine(loaded, filter, ai, intro) { data, filter, ai, intro ->
        if (data == null) return@combine ForYouUiState(filter = filter, aiStatus = ai.status, intro = intro)
        val shown = filter.applyTo(data.titles)
        val rows = ForYouRows.build(shown, data.taste, data.anchors, minRow = if (filter.isActive) 1 else MIN_ROW)
            // Rows are ranked by taste: a chosen order applies inside each of them.
            .map { it.copy(items = filter.applyTo(it.items)) }.toMutableList()
        val picked = filter.applyTo(ai.picks.map { it.item })
        // After films and series: the answer comes late and must not push away what is being looked at.
        if (picked.isNotEmpty()) rows.add(minOf(AI_POSITION, rows.size), ForYouRow(ForYouReason.AI, "", picked))
        ForYouUiState(
            loading = false,
            knowsTaste = data.taste.isNotEmpty(),
            titles = data.titles,
            shownCount = shown.size,
            filter = filter,
            rows = rows,
            aiStatus = ai.status,
            aiReasons = ai.picks.associate { it.item.id to it.reason },
            intro = intro
        )
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, ForYouUiState())

    val seenIds: StateFlow<Set<String>> =
        catalog.activeSeenIds.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    val hasAiKey: StateFlow<Boolean> = aiPreferences.hasKey.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    init {
        posterOptions.bind(viewModelScope)
        // Runs at once, and again if the viewer switches profile.
        viewModelScope.launch { profileManager.activeProfileId.collect { start(askAi = false) } }
    }

    fun setFilter(value: CatalogFilter) {
        filter.value = value
    }

    fun refresh() = start(askAi = true)

    private fun start(askAi: Boolean) = launchLoading {
        catalog.clear()
        if (taste.isIntroDone()) {
            loadRows(general = true)
            suggestWithAi(askAi)
        } else {
            showIntro()
        }
    }

    /** Votes again, whenever the viewer wants. */
    fun openIntro() = launchLoading { showIntro() }

    fun closeIntro() {
        val voted = intro.value?.votes.orEmpty().isNotEmpty()
        launchLoading {
            taste.setIntroDone()
            // The catalogs just loaded are still good: only the favourite genres are missing.
            loadRows(general = false)
            suggestWithAi(askNow = voted)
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

    private suspend fun showIntro() {
        loadCatalogs(generalSources())
        val votes = imdbVotes.load()
        val titles = ForYouRows.introTitles(unseenTitles()) { votes?.get(it.imdbId ?: it.id) }
        if (titles.isEmpty()) {
            // Nothing to vote on, for example without internet: ask again next time.
            loadRows(general = false)
            suggestWithAi(askNow = false)
        } else {
            intro.value = IntroState(titles)
        }
    }

    fun nextIntroPage() = intro.update { it?.copy(page = it.page + 1) }

    /** No vote, then liked, then disliked, then no vote again. */
    fun vote(item: MetaPreview) {
        val current = intro.value ?: return
        val next = when (current.votes[item.id]) {
            null -> true
            true -> false
            false -> null
        }
        intro.value = current.copy(votes = if (next == null) current.votes - item.id else current.votes + (item.id to next))
        viewModelScope.launch { taste.set(item, next) }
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
        return catalog.titles().filter { it.id !in seen && it.imdbId !in seen }.distinctBy { it.imdbId ?: it.id }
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
                        Ai(AiStatus.FAILED, old)
                    }
                }
                AiAnswer.InvalidKey -> Ai(AiStatus.INVALID_KEY, old)
                AiAnswer.LimitReached -> Ai(AiStatus.LIMIT_REACHED, old)
                AiAnswer.Failed -> Ai(AiStatus.FAILED, old)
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
        const val AI_POSITION = 2
        const val MIN_EVIDENCE = 5
        const val SOURCES_PER_GROUP = 10
        const val LOAD_TIMEOUT_MS = 20_000L
        val MAX_AGE_MS = TimeUnit.DAYS.toMillis(7)
    }
}
