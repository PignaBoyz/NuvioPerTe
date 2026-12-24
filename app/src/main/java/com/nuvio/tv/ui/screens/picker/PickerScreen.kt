package com.nuvio.tv.ui.screens.picker

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Button
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.core.picker.PickerAnswers
import com.nuvio.tv.core.picker.PickerSuggestion
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.ui.components.GridContentCard
import com.nuvio.tv.ui.components.LoadingIndicator
import com.nuvio.tv.ui.components.PosterCardStyle
import com.nuvio.tv.ui.components.posteroptions.PosterOptionsHost
import com.nuvio.tv.ui.screens.detail.requestFocusAfterFrames
import com.nuvio.tv.ui.theme.NuvioTheme
import java.time.LocalDate

/** "Scegli tu": suggests three unseen titles, directly or after a few optional questions. */
@Composable
fun PickerScreen(
    viewModel: PickerViewModel = hiltViewModel(),
    onNavigateToDetail: (String, String, String?) -> Unit
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    BackHandler(enabled = state.step != PickerStep.Start) { viewModel.back() }

    // Each step starts with its first button focused.
    val firstFocus = remember(state.step) { FocusRequester() }
    LaunchedEffect(state.step) { if (state.step != PickerStep.Searching) firstFocus.requestFocusAfterFrames() }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(48.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp)
    ) {
        when (val step = state.step) {
            PickerStep.Start -> StartStep(firstFocus, viewModel::surpriseMe, viewModel::startQuestions)
            is PickerStep.Question -> QuestionStep(step.question, state, firstFocus, viewModel)
            PickerStep.Searching -> {
                Title(stringResource(R.string.picker_searching))
                LoadingIndicator()
            }
            is PickerStep.Result -> ResultStep(
                suggestions = step.suggestions,
                firstFocus = firstFocus,
                onOpen = { onNavigateToDetail(it.id, it.apiType, it.sourceAddonBaseUrl) },
                onOptions = { viewModel.posterOptions.show(it, it.sourceAddonBaseUrl) },
                onMore = viewModel::search,
                onRestart = viewModel::startQuestions
            )
        }
    }

    val optionsState by viewModel.posterOptions.state.collectAsStateWithLifecycle()
    PosterOptionsHost(
        state = optionsState,
        controller = viewModel.posterOptions,
        onNavigateToDetail = { id, type, addonBaseUrl -> onNavigateToDetail(id, type, addonBaseUrl) }
    )
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun Title(text: String, subtitle: String? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(text, style = MaterialTheme.typography.headlineLarge, color = NuvioTheme.colors.TextPrimary)
        if (subtitle != null) {
            Text(subtitle, style = MaterialTheme.typography.bodyLarge, color = NuvioTheme.colors.TextSecondary)
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun StartStep(firstFocus: FocusRequester, onSurprise: () -> Unit, onCustomize: () -> Unit) {
    Title(stringResource(R.string.picker_title), stringResource(R.string.picker_intro))
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Button(onClick = onSurprise, modifier = Modifier.focusRequester(firstFocus)) {
            Text(stringResource(R.string.picker_you_choose))
        }
        Button(onClick = onCustomize) { Text(stringResource(R.string.picker_customize)) }
    }
}

@Composable
private fun QuestionStep(
    question: PickerQuestion,
    state: PickerUiState,
    firstFocus: FocusRequester,
    viewModel: PickerViewModel
) {
    val answers = state.answers
    val year = LocalDate.now().year
    val years = remember(year) { (listOf(1970, 1980, 1990, 2000, 2010, 2015) + (2020..year)).distinct() }
    when (question) {
        PickerQuestion.TYPE -> Choices(
            stringResource(R.string.picker_question_type),
            listOf(
                stringResource(R.string.picker_movies) to answers.copy(series = false),
                stringResource(R.string.picker_series) to answers.copy(series = true)
            ),
            skip = answers.copy(series = null), firstFocus, viewModel::answer
        )
        PickerQuestion.GENRES -> GenreChoices(state, firstFocus, viewModel)
        PickerQuestion.YEAR_FROM -> Choices(
            stringResource(R.string.picker_question_year_from),
            years.map { it.toString() to answers.copy(yearFrom = it) },
            skip = answers.copy(yearFrom = null), firstFocus, viewModel::answer
        )
        PickerQuestion.YEAR_TO -> Choices(
            stringResource(R.string.picker_question_year_to),
            years.filter { it >= (answers.yearFrom ?: 0) }.map { it.toString() to answers.copy(yearTo = it) },
            skip = answers.copy(yearTo = null), firstFocus, viewModel::answer
        )
        PickerQuestion.RATING -> Choices(
            stringResource(R.string.picker_question_rating),
            listOf(5f, 6f, 6.5f, 7f, 7.5f, 8f, 8.5f).map { "$it+" to answers.copy(minRating = it) },
            skip = answers.copy(minRating = null), firstFocus, viewModel::answer
        )
        PickerQuestion.DURATION -> Choices(
            stringResource(R.string.picker_question_duration),
            listOf(90, 105, 120, 150).map { stringResource(R.string.picker_minutes, it) to answers.copy(maxMinutes = it) },
            skip = answers.copy(maxMinutes = null), firstFocus, viewModel::answer
        )
        PickerQuestion.MOST_VOTED -> Choices(
            stringResource(R.string.picker_question_voted),
            listOf(stringResource(R.string.picker_yes) to answers.copy(mostVoted = true)),
            skip = answers.copy(mostVoted = false), firstFocus, viewModel::answer
        )
    }
}

@OptIn(ExperimentalTvMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun Choices(
    title: String,
    options: List<Pair<String, PickerAnswers>>,
    skip: PickerAnswers,
    firstFocus: FocusRequester,
    onAnswer: (PickerAnswers) -> Unit
) {
    Title(title, stringResource(R.string.picker_skip_hint))
    Button(onClick = { onAnswer(skip) }, modifier = Modifier.focusRequester(firstFocus)) {
        Text(stringResource(R.string.picker_you_choose))
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        options.forEach { (label, answers) -> Button(onClick = { onAnswer(answers) }) { Text(label) } }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun GenreChoices(state: PickerUiState, firstFocus: FocusRequester, viewModel: PickerViewModel) {
    val chosen = state.answers.genres
    Title(stringResource(R.string.picker_question_genres), stringResource(R.string.picker_genres_hint))
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Button(
            onClick = { viewModel.answer(state.answers.copy(genres = emptySet())) },
            modifier = Modifier.focusRequester(firstFocus)
        ) { Text(stringResource(R.string.picker_you_choose)) }
        if (chosen.isNotEmpty()) {
            Button(onClick = { viewModel.answer(state.answers) }) {
                Text(stringResource(R.string.picker_continue, chosen.size))
            }
        }
    }
    if (state.genres.isEmpty()) LoadingIndicator()
    FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        state.genres.forEach { genre ->
            Button(onClick = { viewModel.toggleGenre(genre) }) { Text(if (genre in chosen) "✓ $genre" else genre) }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun ResultStep(
    suggestions: List<PickerSuggestion>,
    firstFocus: FocusRequester,
    onOpen: (MetaPreview) -> Unit,
    onOptions: (MetaPreview) -> Unit,
    onMore: () -> Unit,
    onRestart: () -> Unit
) {
    if (suggestions.isEmpty()) {
        Title(stringResource(R.string.picker_empty), stringResource(R.string.picker_empty_hint))
    } else {
        Title(stringResource(R.string.picker_result), stringResource(R.string.picker_result_hint))
        Row(horizontalArrangement = Arrangement.spacedBy(32.dp), verticalAlignment = Alignment.Top) {
            suggestions.forEachIndexed { index, suggestion ->
                val item = suggestion.item
                Column(modifier = Modifier.width(150.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    GridContentCard(
                        item = item,
                        onClick = { onOpen(item) },
                        posterCardStyle = PosterCardStyle(width = 150.dp, height = 225.dp),
                        focusRequester = if (index == 0) firstFocus else null,
                        showReleaseInfo = true,
                        onLongPress = { onOptions(item) }
                    )
                    val reason = if (suggestion.matchingGenres.isEmpty()) {
                        item.imdbRating?.let { stringResource(R.string.picker_reason_rating, it.toString()) }
                    } else {
                        stringResource(R.string.picker_reason_genres, suggestion.matchingGenres.joinToString(", "))
                    }
                    if (reason != null) {
                        Text(
                            reason,
                            style = MaterialTheme.typography.bodySmall,
                            color = NuvioTheme.colors.TextSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        val moreModifier = if (suggestions.isEmpty()) Modifier.focusRequester(firstFocus) else Modifier
        if (suggestions.isNotEmpty()) Button(onClick = onMore) { Text(stringResource(R.string.picker_more)) }
        Button(onClick = onRestart, modifier = moreModifier) { Text(stringResource(R.string.picker_restart)) }
    }
}
