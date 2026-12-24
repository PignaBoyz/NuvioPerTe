package com.nuvio.tv.ui.screens.foryou

import android.view.KeyEvent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.theme.NuvioTheme

/** The viewer types their own Gemini key here. A saved key is never shown again. */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun AiKeyDialog(
    hasKey: Boolean,
    onSave: (String, (Boolean?) -> Unit) -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit
) {
    var value by remember { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    val field = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val save = {
        if (value.isNotBlank() && !checking) {
            checking = true
            onSave(value) { accepted ->
                checking = false
                when (accepted) {
                    true -> onDismiss()
                    false -> error = R.string.foryou_ai_refused
                    null -> error = R.string.foryou_ai_unreachable
                }
            }
        }
    }

    NuvioDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.foryou_ai_title),
        subtitle = stringResource(if (hasKey) R.string.foryou_ai_connected else R.string.foryou_ai_explain),
        width = 700.dp
    ) {
        Card(
            onClick = { field.requestFocus() },
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.colors(
                containerColor = NuvioTheme.colors.BackgroundElevated,
                focusedContainerColor = NuvioTheme.colors.BackgroundElevated
            ),
            scale = CardDefaults.scale(focusedScale = 1f)
        ) {
            Box(modifier = Modifier.padding(16.dp)) {
                if (value.isEmpty()) {
                    Text(
                        stringResource(R.string.foryou_ai_placeholder),
                        style = MaterialTheme.typography.bodyMedium,
                        color = NuvioTheme.colors.TextTertiary
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = { value = it; error = null },
                    // The field keeps the arrows for its cursor: without this the remote cannot leave it.
                    modifier = Modifier.fillMaxWidth().focusRequester(field).onPreviewKeyEvent { event ->
                        val isDown = event.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                        if (isDown && event.nativeKeyEvent.action == KeyEvent.ACTION_DOWN) focusManager.moveFocus(FocusDirection.Next)
                        isDown
                    },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = ImeAction.Done
                    ),
                    keyboardActions = KeyboardActions(onDone = { keyboard?.hide(); save() }),
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = NuvioTheme.colors.TextPrimary),
                    cursorBrush = SolidColor(NuvioTheme.colors.Primary)
                )
            }
        }
        error?.let {
            Text(stringResource(it), style = MaterialTheme.typography.bodyMedium, color = NuvioTheme.colors.TextPrimary)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Button(onClick = save) { Text(stringResource(if (checking) R.string.foryou_ai_checking else R.string.action_save)) }
            if (hasKey) {
                Button(onClick = { onRemove(); onDismiss() }) { Text(stringResource(R.string.foryou_ai_remove)) }
            }
            Button(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        }
    }
}
