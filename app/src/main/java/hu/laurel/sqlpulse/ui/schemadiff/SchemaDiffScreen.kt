package hu.laurel.sqlpulse.ui.schemadiff

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.ui.components.BackButton
import hu.laurel.sqlpulse.data.schema.DiffStatus
import hu.laurel.sqlpulse.data.schema.StructureGap
import hu.laurel.sqlpulse.ui.engine.labelRes
import hu.laurel.sqlpulse.ui.components.SectionCaption
import hu.laurel.sqlpulse.ui.theme.LocalSemanticColors
import hu.laurel.sqlpulse.ui.theme.Spacing
import hu.laurel.sqlpulse.ui.theme.sqlPulseTopBarColors

/**
 * Two databases' structures side by side — what dev has that production does not, and the other
 * way round. Read-only by design: §2 rules out DDL, so the screen says what differs and stops
 * there; it never offers the statement that would make the two the same.
 */
@Composable
fun SchemaDiffScreen(
    onBack: () -> Unit,
    viewModel: SchemaDiffViewModel = hiltViewModel(),
) {
    SchemaDiffScreenContent(onBack = onBack, viewModel = viewModel)
}

/** The screen itself, drawn from whatever [SchemaDiffController] it is handed. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SchemaDiffScreenContent(
    onBack: () -> Unit,
    viewModel: SchemaDiffController,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val semantic = LocalSemanticColors.current
    val result = state.result

    // The first table that differs starts open: that is what the reader came for, and the rest
    // of the list is one tap each.
    var expanded by rememberSaveable(result?.tables?.firstOrNull()?.name) {
        mutableStateOf(setOfNotNull(result?.tables?.firstOrNull { it.status == DiffStatus.CHANGED }?.name))
    }

    Scaffold(
        topBar = {
            TopAppBar(
                colors = sqlPulseTopBarColors(),
                title = { Text(stringResource(R.string.schemadiff_title)) },
                navigationIcon = {
                    BackButton(onClick = onBack)
                },
                actions = {
                    IconButton(onClick = viewModel::swap) {
                        Icon(Icons.Default.SwapVert, contentDescription = stringResource(R.string.schemadiff_swap))
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = Spacing.l, end = Spacing.l, top = Spacing.xs, bottom = Spacing.xxl),
            verticalArrangement = Arrangement.spacedBy(Spacing.m),
        ) {
            if (state.connections.isEmpty()) {
                item { Note(stringResource(R.string.schemadiff_no_connections)) }
                return@LazyColumn
            }
            item(key = "side-a") { SideCard(DiffSide.A, state, viewModel) }
            item(key = "side-b") { SideCard(DiffSide.B, state, viewModel) }
            item(key = "options") {
                Options(state, viewModel)
            }
            if (state.enginesDiffer) {
                item(key = "engines-differ") {
                    Note(
                        stringResource(
                            R.string.schemadiff_engines_differ,
                            state.engine(DiffSide.A)?.let { stringResource(it.labelRes()) }.orEmpty(),
                            state.engine(DiffSide.B)?.let { stringResource(it.labelRes()) }.orEmpty(),
                        ),
                    )
                }
                return@LazyColumn
            }
            if (result == null) {
                item(key = "waiting") { Note(stringResource(R.string.schemadiff_waiting)) }
                return@LazyColumn
            }
            item(key = "summary") { Summary(result) }
            if (result.identical) {
                item(key = "identical") {
                    Text(
                        stringResource(R.string.schemadiff_identical),
                        style = MaterialTheme.typography.bodyMedium,
                        color = semantic.success,
                    )
                }
            }
            items(result.tables, key = { "t-${it.status}-${it.name}" }) { table ->
                TableCard(
                    table = table,
                    expanded = table.name in expanded,
                    onToggle = {
                        expanded = if (table.name in expanded) expanded - table.name else expanded + table.name
                    },
                )
            }
            if (result.triggers.isNotEmpty() || result.triggerGap != StructureGap.NONE) {
                item(key = "triggers-caption") {
                    SectionCaption(
                        stringResource(R.string.schemadiff2_section_triggers),
                        modifier = Modifier.padding(top = Spacing.s),
                    )
                }
                if (result.triggers.isNotEmpty()) item(key = "triggers") { TriggerCard(result.triggers) }
                if (result.triggerGap != StructureGap.NONE) {
                    item(key = "triggers-gap") { Note(stringResource(result.triggerGap.triggerLabel())) }
                }
            }
            if (result.unchecked.isNotEmpty()) {
                item(key = "unchecked-caption") {
                    SectionCaption(
                        stringResource(R.string.schemadiff_section_unchecked),
                        modifier = Modifier.padding(top = Spacing.s),
                    )
                }
                item(key = "unchecked") { UncheckedCard(result.unchecked) }
                item(key = "unchecked-note") { Note(stringResource(R.string.schemadiff_incomplete)) }
            }
            item(key = "limits") { Note(stringResource(R.string.schemadiff2_limits)) }
        }
    }
}
