package hu.laurel.sqlpulse.ui.connections

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.ssh.TunnelState
import hu.laurel.sqlpulse.ui.components.BackButton
import hu.laurel.sqlpulse.ui.components.DialogButtons
import hu.laurel.sqlpulse.ui.components.DialogCard
import hu.laurel.sqlpulse.ui.components.DialogHeading
import hu.laurel.sqlpulse.ui.theme.LocalSemanticColors
import hu.laurel.sqlpulse.ui.theme.Shapes
import hu.laurel.sqlpulse.ui.theme.Spacing
import hu.laurel.sqlpulse.ui.theme.sqlPulseTopBarColors

/**
 * Connection editor (§7.2): connection, SSH, MySQL — in that order, because that is the order in
 * which things fail. Save stays disabled until a key is chosen.
 */
@Composable
fun ConnectionEditorScreen(
    onBack: () -> Unit,
    onOpenKeyStore: () -> Unit,
    viewModel: ConnectionEditorViewModel = hiltViewModel(),
) {
    ConnectionEditorScreenContent(onBack = onBack, onOpenKeyStore = onOpenKeyStore, viewModel = viewModel)
}

/** The screen itself, drawn from whatever [ConnectionEditorController] it is handed. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectionEditorScreenContent(
    onBack: () -> Unit,
    onOpenKeyStore: () -> Unit,
    viewModel: ConnectionEditorController,
) {
    val form by viewModel.form.collectAsStateWithLifecycle()
    val keys by viewModel.keys.collectAsStateWithLifecycle()
    val tunnel by viewModel.tunnel.collectAsStateWithLifecycle()
    val serverVersion by viewModel.serverVersion.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val readOnlyOffer by viewModel.readOnlyOffer.collectAsStateWithLifecycle()
    val hostKeyPrompt by viewModel.hostKeyPrompt.collectAsStateWithLifecycle()
    val writeBackPrompt by viewModel.writeBackPrompt.collectAsStateWithLifecycle()
    val semantic = LocalSemanticColors.current

    Scaffold(
        topBar = {
            TopAppBar(
                colors = sqlPulseTopBarColors(),
                title = {
                    Text(
                        stringResource(
                            if (form.id == 0L) R.string.connection_new else R.string.connection_edit,
                        ),
                    )
                },
                navigationIcon = {
                    BackButton(onClick = onBack)
                },
            )
        },
        // Test and save stay at hand at the bottom however long the form gets, as in the design.
        bottomBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.background)
                    .drawBehind { drawRect(semantic.hairline, size = size.copy(height = 1.dp.toPx())) }
                    .navigationBarsPadding()
                    .padding(horizontal = Spacing.l, vertical = Spacing.m),
                horizontalArrangement = Arrangement.spacedBy(Spacing.m),
            ) {
                // Testing a file would only report that a file exists; there is no link to try.
                if (form.engine.hasServer) {
                    OutlinedButton(
                        onClick = { if (tunnel is TunnelState.Active) viewModel.stopTest() else viewModel.test() },
                        enabled = form.canSave,
                        shape = Shapes.button,
                        modifier = Modifier.height(48.dp),
                    ) {
                        Icon(Icons.Default.Bolt, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text(stringResource(R.string.connection_test), modifier = Modifier.padding(start = Spacing.s))
                    }
                }
                Button(
                    onClick = { viewModel.save { onBack() } },
                    enabled = form.canSave,
                    shape = Shapes.button,
                    modifier = Modifier.weight(1f).height(48.dp),
                ) { Text(stringResource(R.string.connection_save)) }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(Spacing.l),
            verticalArrangement = Arrangement.spacedBy(Spacing.l),
        ) {
            // First, because it decides which of the fields below exist at all.
            EngineSection(engine = form.engine, onSelect = viewModel::setEngine)
            IdentitySection(form, viewModel)

            // A file on the phone has no network path, so no tunnel and no server fields; and no
            // connect step to time out, so the query timeout is left at its default.
            if (form.engine.hasServer) {
                SshSection(form, keys, viewModel, onOpenKeyStore)
                ServerSection(form, viewModel)
                TimeoutsSection(form, viewModel)
                TestResult(tunnel = tunnel, serverVersion = serverVersion)
            } else {
                FileSection(
                    form = form,
                    onChoose = viewModel::chooseFile,
                    onRefresh = viewModel::refreshFile,
                    onWriteBack = viewModel::writeBackToOriginal,
                    onReadOnly = { value -> viewModel.update { it.copy(readOnly = value) } },
                )
            }

            error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        }

        hostKeyPrompt?.let { prompt ->
            HostKeyDialog(
                prompt = prompt,
                onAccept = viewModel::acceptHostKey,
                onReject = viewModel::rejectHostKey,
            )
        }

        writeBackPrompt?.let { prompt ->
            WriteBackDialog(
                prompt = prompt,
                onWrite = viewModel::writeBackToOriginal,
                onOverwrite = viewModel::writeBackOverwrite,
                onKeepLocal = viewModel::writeBackDismiss,
                onDismiss = viewModel::writeBackDismiss,
            )
        }

        // Offered, not done: the switch stays the user's, and saying no leaves the connection
        // writable — it will simply ask for an unlock before the first write.
        if (readOnlyOffer) {
            BasicAlertDialog(onDismissRequest = viewModel::dismissReadOnlyOffer) {
                ReadOnlyOfferCard(
                    onAccept = viewModel::acceptReadOnlyOffer,
                    onDecline = viewModel::dismissReadOnlyOffer,
                )
            }
        }
    }
}

/** The offer to make a production connection read-only; declining leaves it writable. */
@Composable
fun ReadOnlyOfferCard(onAccept: () -> Unit, onDecline: () -> Unit) {
    DialogCard {
        DialogHeading(title = stringResource(R.string.policy_read_only_offer_title))
        Text(stringResource(R.string.policy_read_only_offer_body), style = MaterialTheme.typography.bodyMedium)
        DialogButtons(
            cancelLabel = stringResource(R.string.policy_read_only_offer_decline),
            onCancel = onDecline,
            actionLabel = stringResource(R.string.policy_read_only_offer_accept),
            onAction = onAccept,
            enabled = true,
        )
    }
}
