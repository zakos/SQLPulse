package hu.laurel.sqlpulse.ui.connections

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.connection.ConnectionEnvironment
import hu.laurel.sqlpulse.data.connection.ConnectionTimeouts
import hu.laurel.sqlpulse.data.connection.SaveRefusal
import hu.laurel.sqlpulse.data.sql.dialect.DatabaseEngine
import hu.laurel.sqlpulse.data.sql.dialect.SqlDialects
import hu.laurel.sqlpulse.ssh.TunnelState
import hu.laurel.sqlpulse.ui.components.LabeledField
import hu.laurel.sqlpulse.ui.components.SectionCaption
import hu.laurel.sqlpulse.ui.components.SegmentedChoice
import hu.laurel.sqlpulse.ui.engine.labelRes
import hu.laurel.sqlpulse.ui.theme.ConnectionColor
import hu.laurel.sqlpulse.ui.theme.LocalSemanticColors
import hu.laurel.sqlpulse.ui.theme.MonoStyles
import hu.laurel.sqlpulse.ui.theme.Spacing

/** The connection's name, colour and environment: what it is called and how careful to be with it. */
@Composable
internal fun IdentitySection(form: ConnectionForm, viewModel: ConnectionEditorController) {
    val semantic = LocalSemanticColors.current
    Section(stringResource(R.string.connections_title)) {
        LabeledField(
            value = form.name,
            onValueChange = { value -> viewModel.update { it.copy(name = value) } },
            label = { Text(stringResource(R.string.connection_name)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            stringResource(R.string.connection_colour),
            style = MaterialTheme.typography.bodyMedium,
        )
        ColorPicker(
            selected = form.color,
            onSelect = { value -> viewModel.update { it.copy(color = value) } },
        )
        if (form.color == ConnectionColor.Production) {
            Text(
                stringResource(R.string.connection_production),
                color = semantic.production,
                style = MaterialTheme.typography.bodySmall,
            )
        }

        Text(
            stringResource(R.string.connection_environment),
            style = MaterialTheme.typography.bodyMedium,
        )
        SegmentedChoice(
            options = ConnectionEnvironment.ORDER,
            selected = form.environment,
            label = { stringResource(it.shortLabel()) },
            onSelect = viewModel::setEnvironment,
        )
        if (form.environment.isProduction) {
            Text(
                stringResource(
                    if (form.readOnly) {
                        R.string.environment_production_note
                    } else {
                        R.string.environment_production_writable_note
                    },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = if (form.readOnly) semantic.textSecondary else semantic.warning,
            )
            // The policy's own reason, in place, while the form can still be fixed — the
            // save button repeats it, but by then the user has already pressed it.
            form.refusal?.let { refusal ->
                Text(
                    when (refusal) {
                        SaveRefusal.Unprotected ->
                            stringResource(R.string.policy_unprotected)

                        is SaveRefusal.QueryTimeoutTooLong -> stringResource(
                            R.string.policy_query_timeout_too_long,
                            refusal.maxSeconds,
                            refusal.requestedSeconds,
                        )
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

/** Where the database server is and who signs in to it, with the TLS that protects the link. */
@Composable
internal fun ServerSection(form: ConnectionForm, viewModel: ConnectionEditorController) {
    val semantic = LocalSemanticColors.current
    Section(
        stringResource(
            if (form.engine == DatabaseEngine.MYSQL) R.string.section_mysql else R.string.engine_section_server,
        ),
    ) {
        LabeledField(
            value = form.dbHost,
            onValueChange = { value -> viewModel.update { it.copy(dbHost = value) } },
            label = {
                Text(
                    stringResource(
                        if (form.useSsh) R.string.db_host else R.string.db_host_direct,
                    ),
                )
            },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            mono = true,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            LabeledField(
                value = form.dbPort,
                onValueChange = { value -> viewModel.update { it.copy(dbPort = value) } },
                label = { Text(stringResource(R.string.db_port)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Number,
                ),
                modifier = Modifier.weight(1f),
                mono = true,
            )
            LabeledField(
                value = form.database,
                onValueChange = { value -> viewModel.update { it.copy(database = value) } },
                label = { Text(stringResource(R.string.db_name)) },
                singleLine = true,
                modifier = Modifier.weight(2f),
                mono = true,
            )
        }
        LabeledField(
            value = form.dbUser,
            onValueChange = { value -> viewModel.update { it.copy(dbUser = value) } },
            label = {
                Text(
                    stringResource(
                        when (form.engine) {
                            DatabaseEngine.MYSQL -> R.string.db_user
                            DatabaseEngine.SQLSERVER -> R.string.sqlserver_db_user
                            else -> R.string.db_user_generic
                        },
                    ),
                )
            },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            mono = true,
        )
        LabeledField(
            value = form.password,
            onValueChange = { value ->
                viewModel.update { it.copy(password = value, passwordTouched = true) }
            },
            label = {
                Text(
                    stringResource(
                        when (form.engine) {
                            DatabaseEngine.MYSQL -> R.string.db_password
                            DatabaseEngine.SQLSERVER -> R.string.sqlserver_db_password
                            else -> R.string.db_password_generic
                        },
                    ),
                )
            },
            password = true,
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        SwitchRow(
            label = stringResource(R.string.db_read_only),
            checked = form.readOnly,
            onCheckedChange = { value -> viewModel.update { it.copy(readOnly = value) } },
        )
        if (form.engine == DatabaseEngine.SQLSERVER) {
            // The driver does not enforce the flag: say what does, in the place it is set.
            Text(
                stringResource(R.string.sqlserver_read_only_warning),
                style = MaterialTheme.typography.bodySmall,
                color = semantic.warning,
            )
        }

        TlsSection(
            title = when (form.engine) {
                DatabaseEngine.MYSQL -> R.string.tls_mode
                DatabaseEngine.SQLSERVER -> R.string.sqlserver_tls_title
                else -> R.string.tls_mode_generic
            },
            mode = form.sslMode,
            certificate = form.caCertificate,
            onMode = { value -> viewModel.update { it.copy(sslMode = value) } },
            onImport = viewModel::importCertificate,
            onClear = viewModel::clearCertificate,
            caOptional = form.engine == DatabaseEngine.SQLSERVER,
        )
    }
}

/** How long connecting and a single query may take before the app gives up. */
@Composable
internal fun TimeoutsSection(form: ConnectionForm, viewModel: ConnectionEditorController) {
    val semantic = LocalSemanticColors.current
    Section(stringResource(R.string.section_timeouts)) {
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            LabeledField(
                value = form.connectTimeout,
                onValueChange = { value ->
                    viewModel.update { it.copy(connectTimeout = value.filter(Char::isDigit)) }
                },
                label = { Text(stringResource(R.string.timeout_connect)) },
                isError = !ConnectionTimeouts.isValid(form.connectTimeout),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.weight(1f),
                mono = true,
            )
            LabeledField(
                value = form.queryTimeout,
                onValueChange = { value ->
                    viewModel.update { it.copy(queryTimeout = value.filter(Char::isDigit)) }
                },
                label = { Text(stringResource(R.string.timeout_query)) },
                isError = !ConnectionTimeouts.isValid(form.queryTimeout),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.weight(1f),
                mono = true,
            )
        }
        Text(
            stringResource(R.string.timeout_note, ConnectionTimeouts.MAX_SECONDS),
            style = MaterialTheme.typography.bodySmall,
            color = semantic.textSecondary,
        )
    }
}

/**
 * Which database product the connection talks to. Every engine is listed; one whose
 * implementation has not landed yet (SqlDialect.connectable) says so here, and the form cannot be
 * saved while it is selected — phase 2 of docs/tobb-motor-terv.md flips that per engine.
 */
@Composable
internal fun EngineSection(engine: DatabaseEngine, onSelect: (DatabaseEngine) -> Unit) {
    val semantic = LocalSemanticColors.current
    Section(stringResource(R.string.engine_section)) {
        SegmentedChoice(
            options = DatabaseEngine.ORDER,
            selected = engine,
            label = { stringResource(it.labelRes()) },
            onSelect = onSelect,
        )
        val note = when (engine) {
            DatabaseEngine.MYSQL -> R.string.engine_mysql_note
            DatabaseEngine.SQLSERVER -> R.string.engine_sqlserver_note
            DatabaseEngine.SQLITE -> R.string.engine_sqlite_note
            DatabaseEngine.POSTGRESQL -> R.string.engine_postgresql_note
        }
        Text(stringResource(note), style = MaterialTheme.typography.bodySmall, color = semantic.textSecondary)
        if (engine == DatabaseEngine.SQLSERVER) {
            // What is different about SQL Server, said once where the engine is chosen.
            for (line in listOf(R.string.sqlserver_auth_note, R.string.sqlserver_database_note, R.string.sqlserver_script_note)) {
                Text(stringResource(line), style = MaterialTheme.typography.bodySmall, color = semantic.textSecondary)
            }
        }
        if (!SqlDialects.forEngine(engine).connectable) {
            Text(
                stringResource(R.string.engine_coming_soon, stringResource(engine.labelRes())),
                style = MaterialTheme.typography.bodySmall,
                color = semantic.warning,
            )
        }
    }
}

@Composable
internal fun Section(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
        // Flat, as in the design: a caption and the fields under it. Boxes around boxes only
        // made the form longer.
        SectionCaption(title, modifier = Modifier.padding(top = Spacing.m))
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.m)) { content() }
    }
}

@Composable
private fun ColorPicker(selected: ConnectionColor, onSelect: (ConnectionColor) -> Unit) {
    val ground = MaterialTheme.colorScheme.surface
    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        ConnectionColor.entries.forEach { option ->
            val chosen = option == selected
            // The swatch is 36dp, its touch target the full 44; the chosen one gets a ring set
            // off from it by a gap of the card's own colour, so it reads without the fill changing.
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .selectable(selected = chosen, role = Role.RadioButton) { onSelect(option) }
                    .semantics { contentDescription = option.name },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .then(if (chosen) Modifier.border(2.dp, option.value, CircleShape) else Modifier)
                        .padding(if (chosen) 4.dp else 0.dp)
                        .background(option.value, CircleShape)
                        .then(if (chosen) Modifier.border(1.dp, ground, CircleShape) else Modifier),
                )
            }
        }
    }
}

/** A setting that is on or off: its name, and the switch at the end of the line. */
@Composable
internal fun SwitchRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
            modifier = Modifier.weight(1f).padding(end = Spacing.m),
        )
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
internal fun TestResult(tunnel: TunnelState, serverVersion: String?) {
    val semantic = LocalSemanticColors.current
    when (tunnel) {
        is TunnelState.Active -> Text(
            "${stringResource(R.string.state_active)} · ${tunnel.host}:${tunnel.port}" +
                (serverVersion?.let { " · MySQL $it" } ?: ""),
            color = semantic.success,
            style = MonoStyles.cell,
        )

        is TunnelState.Failed -> Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            Text(tunnel.failure.message, color = semantic.danger, style = MaterialTheme.typography.bodySmall)
            // §11: the raw cause is available, but never in the user's face.
            tunnel.failure.detail?.let { detail ->
                var expanded by rememberSaveable(detail) { mutableStateOf(false) }
                TextButton(onClick = { expanded = !expanded }) {
                    Text(stringResource(R.string.error_details))
                }
                if (expanded) {
                    Text(detail, color = semantic.textSecondary, style = MonoStyles.cell)
                }
            }
        }

        is TunnelState.Connecting, is TunnelState.Unlocking -> Text(
            stringResource(R.string.state_connecting),
            color = semantic.warning,
            style = MaterialTheme.typography.bodySmall,
        )

        else -> Unit
    }
}
