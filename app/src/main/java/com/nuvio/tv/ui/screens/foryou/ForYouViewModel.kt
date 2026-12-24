package com.nuvio.tv.ui.screens.foryou

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.core.picker.ForYouRow
import com.nuvio.tv.core.picker.ForYouRows
import com.nuvio.tv.core.picker.PickerAnswers
import com.nuvio.tv.core.picker.SuggestionCatalog
import com.nuvio.tv.core.picker.TasteAnchor
import com.nuvio.tv.core.picker.TitlePicker
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.domain.model.CatalogFilter
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.ui.components.posteroptions.PosterOptionsController
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

data class ForYouUiState(
    val loading: Boolean = true,
    /** False until something was watched, saved or voted: suggestions are then just well rated titles. */
    val knowsTaste: Boolean = true,
    val titles: List<MetaPreview> = emptyList(),
    val shownCount: Int = 0,
    val filter: CatalogFilter = CatalogFilter(),
    val rows: List<ForYouRow> = emptyList()
)

@HiltViewModel
class ForYouViewModel @Inject constructor(
    private val catalog: SuggestionCatalog,
    private val profileManager: ProfileManager,
    val posterOptions: PosterOptionsController
) : ViewModel() {

    private data class Loaded(val titles: List<MetaPreview>, val taste: Map<String, Float>, val anchors: List<TasteAnchor>)

    private val loaded = MutableStateFlow<Loaded?>(null)
    private val filter = MutableStateFlow(CatalogFilter())
    private var refreshJob: Job? = null

    /** Where the focus was, to go back there from the details of a title. */
    var focusedRow = 0
    var focusedItem = 0

    val state: StateFlow<ForYouUiState> = combine(loaded, filter) { data, filter ->
        if (data == null) return@combine ForYouUiState(filter = filter)
        val shown = filter.applyTo(data.titles)
        val rows = ForYouRows.build(shown, data.taste, data.anchors, minRow = if (filter.isActive) 1 else MIN_ROW)
        ForYouUiState(
            loading = false,
            knowsTaste = data.taste.isNotEmpty(),
            titles = data.titles,
            shownCount = shown.size,
            filter = filter,
            // Rows are ranked by taste: a chosen order applies inside each of them.
            rows = rows.map { it.copy(items = filter.applyTo(it.items)) }
        )
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, ForYouUiState())

    val seenIds: StateFlow<Set<String>> =
        catalog.activeSeenIds.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    init {
        posterOptions.bind(viewModelScope)
        // Runs at once, and again if the viewer switches profile.
        viewModelScope.launch { profileManager.activeProfileId.collect { refresh() } }
    }

    fun setFilter(value: CatalogFilter) {
        filter.value = value
    }

    fun refresh() {
        refreshJob?.cancel()
        loaded.value = null
        focusedRow = 0
        focusedItem = 0
        refreshJob = viewModelScope.launch {
            catalog.clear()
            val taste = TitlePicker.tasteWeights(catalog.tasteSignals())
            val favourites = ForYouRows.favouriteGenres(taste).toSet()
            val sources = buildList {
                if (favourites.isNotEmpty()) addAll(catalog.sourcesFor(PickerAnswers(genres = favourites)).take(SOURCES_PER_GROUP))
                addAll(catalog.sourcesFor(PickerAnswers(series = false)).take(SOURCES_PER_GROUP))
                addAll(catalog.sourcesFor(PickerAnswers(series = true)).take(SOURCES_PER_GROUP))
            }.distinct()
            withTimeoutOrNull(LOAD_TIMEOUT_MS) {
                sources.shuffled().chunked(SuggestionCatalog.PARALLEL_REQUESTS).forEach { catalog.load(it) }
            }
            val seen = catalog.seenIds()
            loaded.value = Loaded(
                titles = catalog.titles().filter { it.id !in seen && it.imdbId !in seen }.distinctBy { it.imdbId ?: it.id },
                taste = taste,
                anchors = catalog.anchors()
            )
        }
    }

    private companion object {
        const val MIN_ROW = 4
        const val SOURCES_PER_GROUP = 10
        const val LOAD_TIMEOUT_MS = 20_000L
    }
}
