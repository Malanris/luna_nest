package protect.card_locker.compose

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Reserve identical space for editing and adding. Single-line hints never become floating
 * labels or wrap, even in narrow windows; the row grows once with the user's font setting.
 */
@Composable
internal fun nestQuickInputHeight(): Dp {
    val style = MaterialTheme.typography.bodyLarge
    val lineHeight = with(LocalDensity.current) { style.lineHeight.toDp() }
    return maxOf(56.dp, lineHeight + 32.dp)
}

@Composable
internal fun NestQuickInputField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    hint: String = label,
    enabled: Boolean = true,
    trailingIcon: @Composable (() -> Unit)? = null,
    onDone: () -> Unit
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.height(nestQuickInputHeight()).semantics { contentDescription = label },
        singleLine = true,
        enabled = enabled,
        trailingIcon = trailingIcon,
        textStyle = MaterialTheme.typography.bodyLarge,
        placeholder = { Text(hint, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        shape = RoundedCornerShape(14.dp)
    )
}

@Composable
internal fun NestQuickAddButton(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    FilledIconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.size(width = 56.dp, height = nestQuickInputHeight()),
        shape = RoundedCornerShape(14.dp)
    ) {
        Icon(Icons.Filled.Add, contentDescription = label)
    }
}
