package com.nuvio.tv.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.domain.model.CatalogFilter
import com.nuvio.tv.domain.model.CatalogRow
import com.nuvio.tv.domain.model.CatalogSort
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.ui.screens.detail.requestFocusAfterFrames
import java.time.LocalDate

// A filter or sort needs more than the first page: load this many titles up front.
private const val FILTER_EAGER_ITEMS = 300
private const val FILTER_EAGER_ROUNDS = 15

// A narrow filter keeps the end of the grid in view: stop paging here instead of
// walking the whole catalog, unless the user has really scrolled down.
internal const val FILTER_MAX_SCANNED_ITEMS = 600
internal const val FILTER_SCROLLED_ITEMS = 40

/** Loads the first pages of [row] while [filter] is active; the round limit stops failing catalogs. */
@Composable
fun CatalogFilterEagerLoad(filter: CatalogFilter, row: CatalogRow?, catalogKey: Any, onLoadMore: () -> Unit) {
    var rounds by remember(catalogKey, filter) { mutableIntStateOf(0) }
    LaunchedEffect(catalogKey, filter, row?.items?.size, row?.isLoading) {
        if (filter.isActive && row != null && row.hasMore && !row.isLoading &&
            row.items.size < FILTER_EAGER_ITEMS && rounds < FILTER_EAGER_ROUNDS
        ) {
            rounds++
            onLoadMore()
        }
    }
}

/** Button that opens the filter dialog; changes apply immediately to the catalog behind it. */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun CatalogFilterButton(
    filter: CatalogFilter,
    items: List<MetaPreview>,
    shownCount: Int,
    onFilterChange: (CatalogFilter) -> Unit,
    modifier: Modifier = Modifier
) {
    var open by remember { mutableStateOf(false) }
    Button(onClick = { open = true }, modifier = modifier) {
        Text(
            stringResource(
                if (filter.isActive) R.string.catalog_filter_button_active else R.string.catalog_filter_button
            )
        )
    }
    if (open) {
        CatalogFilterDialog(filter, items, shownCount, onFilterChange, onDismiss = { open = false })
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun CatalogFilterDialog(
    filter: CatalogFilter,
    items: List<MetaPreview>,
    shownCount: Int,
    onFilterChange: (CatalogFilter) -> Unit,
    onDismiss: () -> Unit
) {
    val any = stringResource(R.string.catalog_filter_any)
    val years = remember {
        listOf<Int?>(null) + (1950..2010 step 10) + 2015 + (2018..LocalDate.now().year)
    }
    val ratings = remember { listOf<Float?>(null) + (10..18).map { it / 2f } }
    val genres = remember(items, filter.genre) {
        listOf<String?>(null) + (items.flatMap { it.genres } + listOfNotNull(filter.genre)).distinct().sorted()
    }
    val sortLabels = mapOf(
        CatalogSort.RATING to stringResource(R.string.catalog_filter_sort_rating),
        CatalogSort.NEWEST to stringResource(R.string.catalog_filter_sort_newest),
        CatalogSort.OLDEST to stringResource(R.string.catalog_filter_sort_oldest),
        CatalogSort.TITLE to stringResource(R.string.catalog_filter_sort_title)
    )
    val catalogOrder = stringResource(R.string.catalog_filter_sort_default)
    val nothingElse = stringResource(R.string.catalog_filter_sort_none)
    val firstRow = remember { FocusRequester() }
    LaunchedEffect(Unit) { firstRow.requestFocusAfterFrames() }

    NuvioDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.catalog_filter_title),
        subtitle = if (filter.isActive) {
            stringResource(R.string.catalog_filter_count, shownCount, items.size)
        } else {
            stringResource(R.string.catalog_filter_hint)
        },
        contentPadding = 20.dp,
        contentSpacing = 10.dp
    ) {
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OptionRow(
                stringResource(R.string.catalog_filter_year_from), years, filter.yearFrom,
                { it?.toString() ?: any }, Modifier.focusRequester(firstRow)
            ) { onFilterChange(filter.copy(yearFrom = it)) }
            OptionRow(
                stringResource(R.string.catalog_filter_year_to), years, filter.yearTo, { it?.toString() ?: any }
            ) { onFilterChange(filter.copy(yearTo = it)) }
            OptionRow(
                stringResource(R.string.catalog_filter_rating), ratings, filter.minRating,
                { value -> value?.let { "$it+" } ?: any }
            ) { onFilterChange(filter.copy(minRating = it)) }
            OptionRow(
                stringResource(R.string.catalog_filter_genre), genres, filter.genre, { it ?: any }
            ) { onFilterChange(filter.copy(genre = it)) }
            OptionRow(
                stringResource(R.string.catalog_filter_sort), CatalogSort.entries, filter.sort,
                { sortLabels[it] ?: catalogOrder }
            ) { onFilterChange(filter.copy(sort = it)) }
            OptionRow(
                stringResource(R.string.catalog_filter_then), CatalogSort.entries, filter.thenSort,
                { sortLabels[it] ?: nothingElse }
            ) { onFilterChange(filter.copy(thenSort = it)) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { onFilterChange(CatalogFilter()) }, modifier = Modifier.height(40.dp)) {
                    Text(stringResource(R.string.catalog_filter_reset))
                }
                Button(onClick = onDismiss, modifier = Modifier.height(40.dp)) {
                    Text(stringResource(R.string.catalog_filter_done))
                }
            }
        }
    }
}

/** One line of the dialog: left/right step through the options, OK moves to the next one. */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun <T> OptionRow(
    label: String,
    options: List<T>,
    selected: T,
    text: (T) -> String,
    modifier: Modifier = Modifier,
    onSelect: (T) -> Unit
) {
    fun step(by: Int) {
        val index = options.indexOf(selected).coerceAtLeast(0)
        onSelect(options[(index + by).mod(options.size)])
    }
    Button(
        onClick = { step(1) },
        scale = ButtonDefaults.scale(focusedScale = 1f),
        modifier = modifier
            .fillMaxWidth()
            .height(40.dp)
            .onPreviewKeyEvent { event ->
                val by = when (event.key) {
                    Key.DirectionLeft -> -1
                    Key.DirectionRight -> 1
                    else -> return@onPreviewKeyEvent false
                }
                if (event.type == KeyEventType.KeyDown) step(by)
                true
            }
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.weight(1f))
            Text("‹  ${text(selected)}  ›", style = MaterialTheme.typography.bodyMedium)
        }
    }
}
