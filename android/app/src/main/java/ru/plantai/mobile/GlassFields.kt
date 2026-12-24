package ru.plantai.mobile

import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp

@Composable
internal fun GlassField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: @Composable (() -> Unit)? = null,
    placeholder: @Composable (() -> Unit)? = null,
    leadingIcon: @Composable (() -> Unit)? = null,
    supportingText: @Composable (() -> Unit)? = null,
    enabled: Boolean = true,
    isError: Boolean = false,
    singleLine: Boolean = false,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    shape: Shape = RoundedCornerShape(20.dp),
    textStyle: TextStyle = MaterialTheme.typography.bodyLarge,
) {
    val c = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val outline = when {
        isError -> c.error
        focused -> c.primary
        else -> c.onPrimaryContainer.copy(alpha = .14f)
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        TextField(
            value, onValueChange,
            modifier = Modifier.fillMaxWidth().glass(shape, dense = true)
                .border(if (focused || isError) 1.5.dp else 1.dp, outline, shape),
            enabled = enabled, label = label, placeholder = placeholder,
            leadingIcon = leadingIcon, textStyle = textStyle,
            singleLine = singleLine, minLines = minLines, maxLines = maxLines,
            interactionSource = source, isError = isError, shape = shape,
            keyboardActions = keyboardActions, keyboardOptions = keyboardOptions,
            colors = TextFieldDefaults.colors(
                focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                disabledIndicatorColor = Color.Transparent, errorIndicatorColor = Color.Transparent,
                focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                disabledContainerColor = Color.Transparent, errorContainerColor = Color.Transparent,
                focusedLeadingIconColor = c.primary, unfocusedLeadingIconColor = c.primary,
                unfocusedLabelColor = c.onSurfaceVariant,
            ),
        )
        if (supportingText != null) {
            Box(Modifier.padding(horizontal = 10.dp)) {
                CompositionLocalProvider(LocalContentColor provides if (isError) c.error else c.onSurfaceVariant) {
                    ProvideTextStyle(MaterialTheme.typography.bodySmall, supportingText)
                }
            }
        }
    }
}
