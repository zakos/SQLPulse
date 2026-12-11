package hu.laurel.sqlpulse.ui.connections

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.sql.SslMode
import hu.laurel.sqlpulse.ui.components.SegmentedChoice
import hu.laurel.sqlpulse.ui.theme.LocalSemanticColors
import hu.laurel.sqlpulse.ui.theme.MonoStyles
import hu.laurel.sqlpulse.ui.theme.Shapes
import hu.laurel.sqlpulse.ui.theme.Spacing

/**
 * How the MySQL connection itself is protected (research summary, §1).
 *
 * The verifying modes need the CA that signed the server certificate: a database server usually
 * has an internal CA that no public trust store knows about.
 */
@Composable
internal fun TlsSection(
    @androidx.annotation.StringRes title: Int,
    mode: SslMode,
    certificate: String?,
    onMode: (SslMode) -> Unit,
    onImport: (Uri, String) -> Unit,
    onClear: () -> Unit,
    /** SQL Server verifies against the phone's own CAs when no file is imported (Azure SQL). */
    caOptional: Boolean = false,
) {
    val semantic = LocalSemanticColors.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { onImport(it, it.lastPathSegment ?: "ca.pem") }
    }

    Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
        Text(stringResource(title), style = MaterialTheme.typography.bodyMedium)
        // Four short names on one track, and the chosen one explained under it: the explanation is
        // what matters, but only for the mode that is on.
        SegmentedChoice(
            options = SslMode.entries,
            selected = mode,
            label = { candidate ->
                stringResource(
                    when (candidate) {
                        SslMode.DISABLED -> R.string.tls_disabled_short
                        SslMode.REQUIRED -> R.string.tls_required_short
                        SslMode.VERIFY_CA -> R.string.tls_verify_ca_short
                        SslMode.VERIFY_IDENTITY -> R.string.tls_verify_identity_short
                    },
                )
            },
            onSelect = onMode,
        )
        Text(
            stringResource(
                when (mode) {
                    SslMode.DISABLED -> R.string.tls_disabled_note
                    SslMode.REQUIRED -> R.string.tls_required_note
                    SslMode.VERIFY_CA -> R.string.tls_verify_ca_note
                    SslMode.VERIFY_IDENTITY -> R.string.tls_verify_identity_note
                },
            ),
            style = MaterialTheme.typography.bodySmall,
            color = semantic.textSecondary,
        )

        if (mode.verifiesCertificate) {
            // The imported CA on a line of its own, so a long file name never squeezes the buttons.
            certificate?.let {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.s),
                ) {
                    Icon(Icons.Default.VerifiedUser, contentDescription = null, tint = semantic.success, modifier = Modifier.size(18.dp))
                    Text(
                        it,
                        style = MonoStyles.cell,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onClear) { Text(stringResource(R.string.cancel)) }
                }
            }
            OutlinedButton(
                onClick = { picker.launch(arrayOf("*/*")) },
                shape = Shapes.button,
            ) { Text(stringResource(R.string.tls_import_ca)) }
            if (certificate == null) {
                Text(
                    stringResource(if (caOptional) R.string.sqlserver_tls_public_note else R.string.tls_ca_required),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (caOptional) semantic.textSecondary else semantic.warning,
                )
            }
        }
    }
}
