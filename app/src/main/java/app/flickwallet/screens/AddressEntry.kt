package app.flickwallet.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.flickwallet.R
import app.flickwallet.ui.FlickTextField
import app.flickwallet.ui.IconButton
import app.flickwallet.ui.Icons
import app.flickwallet.ui.T
import app.flickwallet.ui.Txt
import app.flickwallet.ui.address
import app.flickwallet.ui.colors

@Composable
internal fun PasteButton(onPaste: () -> Unit) {
    IconButton(Icons.Paste, stringResource(R.string.action_paste), onPaste, tint = colors.accentText)
}

@Composable
internal fun AddressEntry(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    hint: String,
    clearLabel: String,
    onPaste: () -> Unit,
    onScan: (() -> Unit)?,
    modifier: Modifier = Modifier,
    inputModifier: Modifier = Modifier,
    pasteModifier: Modifier = Modifier,
    clearModifier: Modifier = Modifier,
    errorText: String? = null,
    onFocus: (Boolean) -> Unit = {},
) {
    Column(modifier.fillMaxWidth()) {
        FlickTextField(
            value, onChange,
            inputModifier.fillMaxWidth().padding(horizontal = 16.dp).heightIn(min = 72.dp)
                .onFocusChanged { onFocus(it.isFocused) }.semantics {
                    contentDescription = label
                    if (errorText != null) error(errorText)
                },
            textStyle = T.uiRegular.address().copy(color = colors.ink),
            maxLines = 2,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
            visualTransformation = EvenLinesInput,
            decorationBox = { inner ->
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) Txt(hint, T.body, colors.ink3, maxLines = 2, speak = false)
                    inner()
                }
            },
        )
        Spacer(Modifier.fillMaxWidth().padding(horizontal = 5.dp).height(1.dp).background(colors.handle))
        Row(Modifier.fillMaxWidth().padding(start = 9.dp, end = 5.dp)) {
            Box(pasteModifier) { PasteButton(onPaste) }
            if (onScan != null) ScanButton(onScan)
            Spacer(Modifier.weight(1f))
            if (value.isNotEmpty()) {
                Box(clearModifier) { IconButton(Icons.Close, clearLabel, { onChange("") }, tint = colors.ink2) }
            }
        }
    }
}
