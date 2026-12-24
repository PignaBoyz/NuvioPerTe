package com.nuvio.tv.ui.screens.picker

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.core.picker.ImdbVotes
import com.nuvio.tv.core.picker.PickerAnswers
import com.nuvio.tv.core.picker.PickerSuggestion
import com.nuvio.tv.core.picker.SuggestionCatalog
import com.nuvio.tv.core.picker.SuggestionSource
import com.nuvio.tv.core.picker.TitlePicker
import com.nuvio.tv.ui.components.posteroptions.PosterOptionsController
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
    private val catalog: SuggestionCatalog,
    private val imdbVotes: ImdbVotes,
    val posterOptions: PosterOptionsController
) : ViewModel() {

    private val _state = MutableStateFlow(PickerUiState())
    val state: StateFlow<PickerUiState> = _state.asStateFlow()

    private val alreadyShown = mutableSetOf<String>()
    private var searchJob: Job? = null
    private val warmUp: Job

    init {
        posterOptions.bind(viewModelScope)
        viewModelScope.launch { imdbVotes.load() }
        // Fills the genre question and gives the first search a head start.
        warmUp = viewModelScope.launch {
            catalog.sources().shuffled().take(WARM_UP_SOURCES).chunked(PARALLEL_REQUESTS).forEach { load(it) }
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
            val seen = catalog.seenIds()
            fun available() = catalog.titles().filter { item ->
                item.id !in seen && item.imdbId !in seen && item.id !in alreadyShown && TitlePicker.matches(item, answers)
            }
            withTimeoutOrNull(SEARCH_TIMEOUT_MS) {
                val remaining = catalog.sourcesFor(answers).filter { !catalog.isLoaded(it) }
                for (batch in remaining.chunked(PARALLEL_REQUESTS)) {
                    if (available().distinctBy { it.id }.size >= ENOUGH_CANDIDATES) break
                    load(batch)
                }
            }
            val votes = if (answers.mostVoted) imdbVotes.load() else null
            val suggestions = TitlePicker.pick(
                candidates = available(),
                answers = answers,
                taste = TitlePicker.tasteWeights(catalog.tasteSignals()),
                votes = { item -> votes?.get(item.imdbId ?: item.id) }
            )
            suggestions.forEach { alreadyShown += it.item.id }
            _state.update { it.copy(step = PickerStep.Result(suggestions)) }
        }
    }

    private fun questionsFor(answers: PickerAnswers) =
        PickerQuestion.entries.filter { it != PickerQuestion.DURATION || answers.series != true }

    private suspend fun load(batch: List<SuggestionSource>) {
        catalog.load(batch)
        _state.update { state ->
            state.copy(genres = catalog.titles().flatMap { it.genres }.groupingBy { it }.eachCount()
                .filterValues { it >= MIN_TITLES_PER_GENRE }.keys.sorted())
        }
    }

    private companion object {
        const val WARM_UP_SOURCES = 12
        const val PARALLEL_REQUESTS = SuggestionCatalog.PARALLEL_REQUESTS
        const val ENOUGH_CANDIDATES = 60
        const val MIN_TITLES_PER_GENRE = 2
        const val SEARCH_TIMEOUT_MS = 20_000L
    }
}
