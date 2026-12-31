package com.openradio.twrmessenger.ui.components

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText

/**
 * Text field for a callsign. It only displays capitals: changing the text while the keyboard is
 * still composing it makes fast typing lose letters. Callers convert [value] themselves.
 */
@Composable
fun CallsignField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    error: String? = null,
) {
    OutlinedTextField(
        value = value,
        onValueChange = { if (it.length <= MAX_LENGTH) onValueChange(it) },
        label = { Text(label) },
        singleLine = true,
        isError = error != null,
        supportingText = error?.let { { Text(it) } },
        visualTransformation = { text ->
            val capitals = String(CharArray(text.length) { text[it].uppercaseChar() })
            TransformedText(AnnotatedString(capitals), OffsetMapping.Identity)
        },
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.Characters,
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Ascii,
        ),
        modifier = modifier,
    )
}

/** Six characters, a dash and a two-digit SSID. */
private const val MAX_LENGTH = 9
