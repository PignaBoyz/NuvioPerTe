package com.nuvio.tv.ui.screens.foryou

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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

/** "Per te": rows of unseen titles chosen from what the profile watched, saved and voted. */
@Composable
fun ForYouScreen(
    viewModel: ForYouViewModel = hiltViewModel(),
    onNavigateToDetail: (String, String, String?) -> Unit
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val seenIds by viewModel.seenIds.collectAsStateWithLifecycle()
    val headerFocus = remember { FocusRequester() }
    var hasFocus by remember { mutableStateOf(false) }
    // Coming back from a title: focus the card that was open.
    var restoreFocus by remember { mutableStateOf(!state.loading) }

    LaunchedEffect(Unit) { if (state.rows.isEmpty()) headerFocus.requestFocusAfterFrames() }
    LaunchedEffect(state.loading) {
        // The menu may have been opened while loading: do not take the focus away from it.
        if (!state.loading && hasFocus) restoreFocus = true
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().onFocusChanged { hasFocus = it.hasFocus },
        contentPadding = PaddingValues(vertical = 32.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp)
    ) {
        item(key = "header") { Header(state, headerFocus, viewModel) }
        itemsIndexed(state.rows, key = { _, row -> "${row.reason}:${row.name}" }) { index, row ->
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
                focusedItemIndex = if (restoreFocus && index == viewModel.focusedRow) viewModel.focusedItem else -1,
                onItemFocused = { itemIndex ->
                    restoreFocus = false
                    viewModel.focusedRow = index
                    viewModel.focusedItem = itemIndex
                }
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
        }
        if (state.loading) LoadingIndicator()
    }
}

@Composable
private fun ForYouRow.toCatalogRow(): CatalogRow {
    val title = when (reason) {
        ForYouReason.MOVIES -> stringResource(R.string.foryou_movies)
        ForYouReason.SERIES -> stringResource(R.string.foryou_series)
        ForYouReason.LIKED -> stringResource(R.string.foryou_because_liked, name)
        ForYouReason.WATCHED -> stringResource(R.string.foryou_because_watched, name)
        ForYouReason.GENRE -> stringResource(R.string.foryou_genre, name)
    }
    return remember(this, title) {
        CatalogRow(
            addonId = "for_you",
            addonName = "",
            addonBaseUrl = "",
            catalogId = "$reason:$name",
            catalogName = title,
            type = ContentType.MOVIE,
            items = items,
            hasMore = false
        )
    }
}
