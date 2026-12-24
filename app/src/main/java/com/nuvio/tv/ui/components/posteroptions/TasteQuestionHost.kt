package com.nuvio.tv.ui.components.posteroptions

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.theme.NuvioTheme

/** Asks for a thumbs up or down right after a title is marked as watched. */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun TasteQuestionHost(viewModel: TasteViewModel) {
    val question by viewModel.question.collectAsStateWithLifecycle()
    val item = question ?: return
    val firstButton = remember { FocusRequester() }

    LaunchedEffect(item) { firstButton.requestFocus() }

    NuvioDialog(
        onDismiss = { viewModel.answer(item, null) },
        title = item.name,
        subtitle = stringResource(R.string.picker_liked_question),
        contentSpacing = NuvioTheme.spacing.sm
    ) {
        listOf(true to R.string.picker_liked, false to R.string.picker_disliked, null to R.string.picker_liked_skip)
            .forEach { (liked, label) ->
                Button(
                    onClick = { viewModel.answer(item, liked) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(if (liked == true) Modifier.focusRequester(firstButton) else Modifier),
                    colors = ButtonDefaults.colors(
                        containerColor = NuvioTheme.colors.BackgroundCard,
                        contentColor = NuvioTheme.colors.TextPrimary
                    )
                ) {
                    Text(stringResource(label))
                }
            }
    }
}
