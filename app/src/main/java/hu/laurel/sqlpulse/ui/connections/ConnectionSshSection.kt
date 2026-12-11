package hu.laurel.sqlpulse.ui.connections

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.db.SshKeyEntity
import hu.laurel.sqlpulse.data.sql.dialect.DatabaseEngine
import hu.laurel.sqlpulse.ssh.SshAuthMethod
import hu.laurel.sqlpulse.ui.components.LabeledField
import hu.laurel.sqlpulse.ui.components.SegmentedChoice
import hu.laurel.sqlpulse.ui.engine.labelRes
import hu.laurel.sqlpulse.ui.theme.LocalSemanticColors
import hu.laurel.sqlpulse.ui.theme.MonoStyles
import hu.laurel.sqlpulse.ui.theme.Shapes
import hu.laurel.sqlpulse.ui.theme.Spacing

/**
 * The SSH tunnel: whether there is one, and when there is, where it goes and how it signs in.
 * Both are sections of their own, as the design draws them.
 */
@Composable
internal fun SshSection(
    form: ConnectionForm,
    keys: List<SshKeyEntity>,
    viewModel: ConnectionEditorController,
    onOpenKeyStore: () -> Unit,
) {
    val semantic = LocalSemanticColors.current
    Section(stringResource(R.string.section_ssh)) {
        SwitchRow(
            label = stringResource(R.string.ssh_use_tunnel),
            checked = form.useSsh,
            onCheckedChange = viewModel::setUseSsh,
        )
        if (!form.useSsh) {
            // Stated plainly once: the port has to be reachable from the phone's network.
            Text(
                stringResource(
                    when (form.engine) {
                        DatabaseEngine.MYSQL -> R.string.ssh_direct_note
                        DatabaseEngine.SQLSERVER -> R.string.sqlserver_ssh_direct_note
                        else -> R.string.ssh_direct_note_generic
                    },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = semantic.warning,
            )
        }
    }

    if (form.useSsh) {
        Section(stringResource(R.string.section_ssh_details)) {
            LabeledField(
                value = form.sshHost,
                onValueChange = { value -> viewModel.update { it.copy(sshHost = value) } },
                label = { Text(stringResource(R.string.ssh_host)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                mono = true,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                LabeledField(
                    value = form.sshPort,
                    onValueChange = { value -> viewModel.update { it.copy(sshPort = value) } },
                    label = { Text(stringResource(R.string.ssh_port)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                    ),
                    modifier = Modifier.weight(1f),
                    mono = true,
                )
                LabeledField(
                    value = form.sshUser,
                    onValueChange = { value -> viewModel.update { it.copy(sshUser = value) } },
                    label = { Text(stringResource(R.string.ssh_user)) },
                    singleLine = true,
                    modifier = Modifier.weight(2f),
                    mono = true,
                )
            }

            JumpHostFields(form, keys, viewModel, onOpenKeyStore)

            SegmentedChoice(
                options = SshAuthMethod.entries,
                selected = form.sshAuthMethod,
                label = { stringResource(it.labelRes()) },
                onSelect = { method -> viewModel.update { it.copy(sshAuthMethod = method) } },
            )

            when (form.sshAuthMethod) {
                SshAuthMethod.KEY -> {
                    KeyPicker(
                        keys = keys,
                        selectedId = form.sshKeyId,
                        onSelect = { id -> viewModel.update { it.copy(sshKeyId = id) } },
                        onOpenKeyStore = onOpenKeyStore,
                    )
                    if (form.sshKeyId == null) {
                        Text(
                            stringResource(R.string.ssh_key_required),
                            color = semantic.warning,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }

                SshAuthMethod.PASSWORD -> {
                    LabeledField(
                        value = form.sshPassword,
                        onValueChange = { value ->
                            viewModel.update {
                                it.copy(sshPassword = value, sshPasswordTouched = true)
                            }
                        },
                        label = { Text(stringResource(R.string.ssh_password)) },
                        singleLine = true,
                        password = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        stringResource(R.string.ssh_password_note),
                        color = semantic.textSecondary,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}

/** The optional first hop, and its own credential when it has one. */
@Composable
private fun JumpHostFields(
    form: ConnectionForm,
    keys: List<SshKeyEntity>,
    viewModel: ConnectionEditorController,
    onOpenKeyStore: () -> Unit,
) {
    val semantic = LocalSemanticColors.current
    // The optional first hop, for a network where the SSH host is not reachable from
    // outside. Left empty, nothing about the connection changes.
    LabeledField(
        value = form.jumpHost,
        onValueChange = { value -> viewModel.update { it.copy(jumpHost = value) } },
        label = { Text(stringResource(R.string.ssh_jump_host)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
        mono = true,
    )
    if (form.jumpHost.isNotBlank()) {
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            LabeledField(
                value = form.jumpPort,
                onValueChange = { value -> viewModel.update { it.copy(jumpPort = value) } },
                label = { Text(stringResource(R.string.ssh_port)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Number,
                ),
                modifier = Modifier.weight(1f),
                mono = true,
            )
            LabeledField(
                value = form.jumpUser,
                onValueChange = { value -> viewModel.update { it.copy(jumpUser = value) } },
                label = { Text(stringResource(R.string.ssh_user)) },
                singleLine = true,
                modifier = Modifier.weight(2f),
                mono = true,
            )
        }

        // The two hops can be different machines run by different people, so the first
        // one may carry its own credential. Off keeps the old arrangement, which is
        // what every connection saved so far has.
        SwitchRow(
            label = stringResource(R.string.ssh_jump_separate_credential),
            checked = form.jumpSeparateCredential,
            onCheckedChange = { value -> viewModel.update { it.copy(jumpSeparateCredential = value) } },
        )
        Text(
            stringResource(
                if (form.jumpSeparateCredential) {
                    R.string.ssh_jump_separate_note
                } else {
                    R.string.ssh_jump_shared_note
                },
            ),
            color = semantic.textSecondary,
            style = MaterialTheme.typography.bodySmall,
        )

        if (form.jumpSeparateCredential) {
            SegmentedChoice(
                options = SshAuthMethod.entries,
                selected = form.jumpAuthMethod,
                label = { stringResource(it.labelRes()) },
                onSelect = { method -> viewModel.update { it.copy(jumpAuthMethod = method) } },
            )
            when (form.jumpAuthMethod) {
                SshAuthMethod.KEY -> {
                    Text(
                        stringResource(R.string.ssh_jump_key),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    KeyPicker(
                        keys = keys,
                        selectedId = form.jumpKeyId,
                        onSelect = { id -> viewModel.update { it.copy(jumpKeyId = id) } },
                        onOpenKeyStore = onOpenKeyStore,
                    )
                    if (form.jumpKeyId == null) {
                        Text(
                            stringResource(R.string.ssh_key_required),
                            color = semantic.warning,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }

                SshAuthMethod.PASSWORD -> LabeledField(
                    value = form.jumpPassword,
                    onValueChange = { value ->
                        viewModel.update {
                            it.copy(jumpPassword = value, jumpPasswordTouched = true)
                        }
                    },
                    label = { Text(stringResource(R.string.ssh_jump_password)) },
                    singleLine = true,
                    password = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun KeyPicker(
    keys: List<SshKeyEntity>,
    selectedId: Long?,
    onSelect: (Long) -> Unit,
    onOpenKeyStore: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
        Text(stringResource(R.string.ssh_key), style = MaterialTheme.typography.bodyMedium)
        if (keys.isEmpty()) {
            OutlinedButton(onClick = onOpenKeyStore, shape = Shapes.button) {
                Text(stringResource(R.string.keys_empty_action))
            }
        } else {
            keys.forEach { key ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelect(key.id) }
                        .padding(vertical = Spacing.s),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    androidx.compose.material3.RadioButton(
                        selected = key.id == selectedId,
                        onClick = { onSelect(key.id) },
                    )
                    Column(modifier = Modifier.padding(start = Spacing.s)) {
                        Text(key.name, style = MaterialTheme.typography.bodyMedium)
                        Text(key.fingerprint, style = MonoStyles.fingerprint)
                    }
                }
            }
        }
    }
}

/** The name of a way to sign in to SSH, as the segmented choice shows it. */
@StringRes
private fun SshAuthMethod.labelRes(): Int = when (this) {
    SshAuthMethod.KEY -> R.string.ssh_auth_key
    SshAuthMethod.PASSWORD -> R.string.ssh_auth_password
}
