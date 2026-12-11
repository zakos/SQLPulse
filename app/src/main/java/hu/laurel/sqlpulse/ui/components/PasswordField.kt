// The import of the deprecated mask is itself a warning, so the suppression covers the file; the
// file holds this one field and nothing else.
@file:Suppress("DEPRECATION")

package hu.laurel.sqlpulse.ui.components

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.PasswordVisualTransformation

/**
 * A masked field for a password or passphrase: the one place the app draws one.
 *
 * It stays on the value-based field with [PasswordVisualTransformation] on purpose. The secure
 * field Material3 offers instead (OutlinedSecureTextField) reads a platform setting at API 37
 * that the screenshot renderer (Paparazzi's layoutlib) does not implement, so every screen with a
 * password on it would stop drawing in the tests. Keeping the deprecated mask here, and only here,
 * leaves the move to a single file once the renderer catches up.
 */
@Composable
fun PasswordField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    isError: Boolean = false,
    singleLine: Boolean = true,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    trailingIcon: (@Composable () -> Unit)? = null,
    textStyle: TextStyle = LocalTextStyle.current,
    colors: TextFieldColors = OutlinedTextFieldDefaults.colors(),
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        textStyle = textStyle,
        label = label,
        trailingIcon = trailingIcon,
        isError = isError,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = keyboardOptions,
        singleLine = singleLine,
        colors = colors,
    )
}
