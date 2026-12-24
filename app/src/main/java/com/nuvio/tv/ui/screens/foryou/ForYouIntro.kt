package com.nuvio.tv.ui.screens.foryou

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.ui.components.GridContentCard
import com.nuvio.tv.ui.components.PosterCardStyle
import com.nuvio.tv.ui.screens.detail.requestFocusAfterFrames
import com.nuvio.tv.ui.theme.NuvioTheme

/** The viewer picks titles they liked, so that suggestions start from something. */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun ForYouIntro(
    intro: IntroState,
    onPick: (MetaPreview) -> Unit,
    onMore: () -> Unit,
    onDone: () -> Unit
) {
    val firstCard = remember { FocusRequester() }
    LaunchedEffect(Unit) { firstCard.requestFocusAfterFrames() }
    LazyVerticalGrid(
        columns = GridCells.Fixed(IntroState.COLUMNS),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = NuvioTheme.spacing.xxxl, vertical = 32.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item(key = "header", span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    stringResource(R.string.foryou_intro_title),
                    style = MaterialTheme.typography.headlineLarge,
                    color = NuvioTheme.colors.TextPrimary
                )
                Text(
                    stringResource(R.string.foryou_intro_hint),
                    style = MaterialTheme.typography.bodyLarge,
                    color = NuvioTheme.colors.TextSecondary
                )
                Text(
                    if (intro.missing > 0) stringResource(R.string.foryou_intro_missing, intro.missing)
                    else stringResource(R.string.foryou_intro_enough),
                    style = MaterialTheme.typography.bodyLarge,
                    color = NuvioTheme.colors.TextPrimary
                )
                IntroButtons(intro, onDone)
            }
        }
        itemsIndexed(intro.shown, key = { _, item -> "${item.apiType}:${item.id}" }) { index, item ->
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                GridContentCard(
                    item = item,
                    onClick = { onPick(item) },
                    posterCardStyle = PosterCardStyle(width = 126.dp, height = 189.dp),
                    isWatched = item.id in intro.picked,
                    focusRequester = if (index == 0) firstCard else null
                )
                Text(
                    if (item.id in intro.picked) stringResource(R.string.foryou_intro_picked) else "",
                    style = MaterialTheme.typography.labelMedium,
                    color = NuvioTheme.colors.TextPrimary,
                    maxLines = 1
                )
            }
        }
        // Again at the bottom, where the viewer ends up.
        item(key = "footer", span = { GridItemSpan(maxLineSpan) }) { IntroButtons(intro, onDone, onMore) }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun IntroButtons(intro: IntroState, onDone: () -> Unit, onMore: (() -> Unit)? = null) {
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Button(onClick = onDone) {
            Text(
                if (intro.missing > 0) stringResource(R.string.foryou_intro_skip)
                else stringResource(R.string.foryou_intro_done, intro.picked.size)
            )
        }
        if (onMore != null && intro.hasMore) Button(onClick = onMore) { Text(stringResource(R.string.foryou_intro_more)) }
    }
}
