package com.nuvio.tv.ui.screens.foryou

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Button
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.core.picker.ForYouReason
import com.nuvio.tv.core.picker.ForYouRow
import com.nuvio.tv.domain.model.CatalogRow
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.ui.components.CatalogFilterButton
import com.nuvio.tv.ui.components.CatalogRowSection
import com.nuvio.tv.ui.components.LoadingIndicator
import com.nuvio.tv.ui.components.posteroptions.PosterOptionsHost
import com.nuvio.tv.ui.screens.detail.requestFocusAfterFrames
import com.nuvio.tv.ui.theme.NuvioTheme
import kotlinx.coroutines.delay

/** "Per te": rows of unseen titles chosen from what the profile watched, saved and voted. */
@Composable
fun ForYouScreen(
    viewModel: ForYouViewModel = hiltViewModel(),
    onNavigateToDetail: (String, String, String?) -> Unit
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val intro = state.intro
    if (intro != null) {
        ForYouIntro(intro, onPick = viewModel::pick, onMore = viewModel::showMoreTitles, onDone = viewModel::closeIntro)
    } else {
        BackHandler(enabled = state.aiOpen) { viewModel.openAi(false) }
        // Each page has its own scrolling and focus.
        key(state.aiOpen) {
            ForYouSuggestions(state, if (state.aiOpen) state.aiRows else state.rows, viewModel, onNavigateToDetail)
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun ForYouSuggestions(
    state: ForYouUiState,
    rows: List<ForYouRow>,
    viewModel: ForYouViewModel,
    onNavigateToDetail: (String, String, String?) -> Unit
) {
    val seenIds by viewModel.seenIds.collectAsStateWithLifecycle()
    val headerFocus = remember { FocusRequester() }
    var hasFocus by remember { mutableStateOf(false) }
    // Coming back from a title: focus the card that was open.
    var restoreFocus by remember { mutableStateOf(!state.loading && (!state.aiOpen || viewModel.focusedRow != null)) }

    LaunchedEffect(Unit) { if (rows.isEmpty() || state.aiOpen) headerFocus.requestFocusAfterFrames() }
    LaunchedEffect(state.loading) {
        // The menu may have been opened while loading: do not take the focus away from it.
        if (!state.loading && hasFocus && !state.aiOpen) restoreFocus = true
    }
    LaunchedEffect(restoreFocus) {
        // The card may be gone, for example just marked as seen: follow the viewer again.
        delay(RESTORE_TIMEOUT_MS)
        restoreFocus = false
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().onFocusChanged { hasFocus = it.hasFocus },
        contentPadding = PaddingValues(vertical = 32.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp)
    ) {
        item(key = "header") {
            if (state.aiOpen) AiHeader(state, headerFocus, viewModel) else Header(state, headerFocus, viewModel)
        }
        items(rows, key = { it.key }) { row ->
            val isFocusTarget = (viewModel.focusedRow ?: rows.first().key) == row.key
            var focusedId by remember { mutableStateOf<String?>(null) }
            CatalogRowSection(
                catalogRow = row.toCatalogRow(),
                onItemClick = { id, type, _ ->
                    val item = row.items.firstOrNull { it.id == id }
                    onNavigateToDetail(id, item?.apiType ?: type, item?.sourceAddonBaseUrl)
                },
                showSeeAll = false,
                showAddonName = false,
                showCatalogTypeSuffix = false,
                isItemWatched = { it.id in seenIds || it.imdbId in seenIds },
                onItemLongPress = { item, _ -> viewModel.posterOptions.show(item, item.sourceAddonBaseUrl) },
                focusedItemIndex = if (restoreFocus && isFocusTarget) viewModel.focusedItem else -1,
                onItemFocused = { itemIndex ->
                    focusedId = row.items.getOrNull(itemIndex)?.id
                    // Coming back, the system first focuses the leftmost visible card: that is not a choice.
                    if (!restoreFocus || (isFocusTarget && itemIndex == viewModel.focusedItem)) {
                        restoreFocus = false
                        viewModel.focusedRow = row.key
                        viewModel.focusedItem = itemIndex
                    }
                }
            )
            if (state.aiOpen) {
                Text(
                    state.aiReasons[focusedId ?: row.items.first().id].orEmpty(),
                    modifier = Modifier.padding(horizontal = NuvioTheme.spacing.xxxl),
                    style = MaterialTheme.typography.bodyLarge,
                    color = NuvioTheme.colors.TextSecondary,
                    maxLines = 2
                )
            }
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
private fun Header(state: ForYouUiState, focus: FocusRequester, viewModel: ForYouViewModel) {
    Column(
        modifier = Modifier.padding(horizontal = NuvioTheme.spacing.xxxl),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            stringResource(R.string.foryou_title),
            style = MaterialTheme.typography.headlineLarge,
            color = NuvioTheme.colors.TextPrimary
        )
        Text(
            stringResource(
                when {
                    state.loading -> R.string.foryou_loading
                    state.rows.isEmpty() -> R.string.foryou_empty
                    !state.knowsTaste -> R.string.foryou_no_taste
                    else -> R.string.foryou_note
                }
            ),
            style = MaterialTheme.typography.bodyLarge,
            color = NuvioTheme.colors.TextSecondary
        )
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            CatalogFilterButton(
                filter = state.filter,
                items = state.titles,
                shownCount = state.shownCount,
                onFilterChange = viewModel::setFilter,
                modifier = Modifier.focusRequester(focus)
            )
            Button(onClick = viewModel::refresh) { Text(stringResource(R.string.foryou_refresh)) }
            Button(onClick = viewModel::openIntro) { Text(stringResource(R.string.foryou_vote)) }
            Button(onClick = { viewModel.openAi(true) }) { Text(stringResource(R.string.foryou_ai)) }
        }
        if (state.loading) LoadingIndicator()
    }
}

/** What the AI chose, how it is going, and the key it needs. */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun AiHeader(state: ForYouUiState, focus: FocusRequester, viewModel: ForYouViewModel) {
    var editingKey by remember { mutableStateOf(false) }
    val hasKey by viewModel.hasAiKey.collectAsStateWithLifecycle()
    Column(
        modifier = Modifier.padding(horizontal = NuvioTheme.spacing.xxxl),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            stringResource(R.string.foryou_ai_title),
            style = MaterialTheme.typography.headlineLarge,
            color = NuvioTheme.colors.TextPrimary
        )
        Text(
            stringResource(if (hasKey) state.aiStatus.message() else R.string.foryou_ai_no_key),
            style = MaterialTheme.typography.bodyLarge,
            color = NuvioTheme.colors.TextSecondary
        )
        if (hasKey && state.aiError.isNotEmpty()) {
            Text(
                stringResource(R.string.foryou_ai_error, state.aiError),
                style = MaterialTheme.typography.bodyMedium,
                color = NuvioTheme.colors.TextSecondary
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Button(
                onClick = { if (!hasKey) editingKey = true else if (state.aiStatus != AiStatus.LOADING) viewModel.refreshAi() },
                modifier = Modifier.focusRequester(focus)
            ) { Text(stringResource(if (hasKey) R.string.foryou_ai_refresh else R.string.foryou_ai_add_key)) }
            Button(onClick = viewModel::openIntro) { Text(stringResource(R.string.foryou_vote)) }
            if (hasKey) Button(onClick = { editingKey = true }) { Text(stringResource(R.string.foryou_ai_change_key)) }
            Button(onClick = { viewModel.openAi(false) }) { Text(stringResource(R.string.foryou_ai_back)) }
        }
        if (hasKey && state.aiStatus == AiStatus.LOADING) LoadingIndicator()
    }
    if (editingKey) {
        AiKeyDialog(
            hasKey = hasKey,
            onSave = viewModel::saveAiKey,
            onRemove = viewModel::removeAiKey,
            onDismiss = { editingKey = false }
        )
    }
}

private fun AiStatus.message(): Int = when (this) {
    AiStatus.READY -> R.string.foryou_ai_ready
    // With a key the AI is off only while the titles are loading.
    AiStatus.OFF, AiStatus.LOADING -> R.string.foryou_ai_loading
    AiStatus.NEEDS_VOTES -> R.string.foryou_ai_needs_votes
    AiStatus.INVALID_KEY -> R.string.foryou_ai_invalid
    AiStatus.LIMIT_REACHED -> R.string.foryou_ai_limit
    AiStatus.FAILED -> R.string.foryou_ai_failed
}

private val ForYouRow.key: String get() = "$reason:$name"

@Composable
private fun ForYouRow.toCatalogRow(): CatalogRow {
    val title = when (reason) {
        ForYouReason.MOVIES -> stringResource(R.string.foryou_movies)
        ForYouReason.SERIES -> stringResource(R.string.foryou_series)
        ForYouReason.AI_MOVIES -> stringResource(R.string.foryou_ai_movies)
        ForYouReason.AI_SERIES -> stringResource(R.string.foryou_ai_series)
        ForYouReason.LIKED -> stringResource(R.string.foryou_because_liked, name)
        ForYouReason.WATCHED -> stringResource(R.string.foryou_because_watched, name)
        ForYouReason.GENRE -> stringResource(R.string.foryou_genre, name)
    }
    return remember(this, title) {
        CatalogRow(
            addonId = "for_you",
            addonName = "",
            addonBaseUrl = "",
            catalogId = key,
            catalogName = title,
            type = ContentType.MOVIE,
            items = items,
            hasMore = false
        )
    }
}

private const val RESTORE_TIMEOUT_MS = 1_500L
