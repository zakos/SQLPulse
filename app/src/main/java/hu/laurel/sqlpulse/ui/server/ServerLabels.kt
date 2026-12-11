package hu.laurel.sqlpulse.ui.server

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.schema.FactKind
import hu.laurel.sqlpulse.data.schema.PresentedFact
import hu.laurel.sqlpulse.data.schema.ServerFactView

@StringRes
internal fun ServerPanel.labelRes(): Int = when (this) {
    ServerPanel.QUERIES -> R.string.server_panel_queries
    ServerPanel.TRANSACTIONS -> R.string.server_panel_transactions
    ServerPanel.LOCKS -> R.string.server_panel_locks
    ServerPanel.REPLICATION -> R.string.server_panel_replication
    ServerPanel.SLOW -> R.string.server_panel_slow
    ServerPanel.USERS -> R.string.server_panel_users
}

/** What an empty panel means, which is different for each of them. */
@StringRes
internal fun ServerPanel.emptyRes(): Int = when (this) {
    ServerPanel.QUERIES -> R.string.server_no_queries
    ServerPanel.TRANSACTIONS -> R.string.server_no_transactions
    ServerPanel.LOCKS -> R.string.server_no_locks
    ServerPanel.REPLICATION -> R.string.server_no_replication
    ServerPanel.SLOW -> R.string.slow_empty_title
    ServerPanel.USERS -> R.string.server_no_users
}

/** The localized name of an overview row; a variable nobody mapped keeps its raw name. */
@Composable
internal fun factLabel(fact: PresentedFact): String = when (fact.kind) {
    FactKind.VERSION -> stringResource(R.string.fact_version)
    FactKind.BUILD -> stringResource(R.string.fact_build)
    FactKind.EDITION -> stringResource(R.string.fact_edition)
    FactKind.LEVEL -> stringResource(R.string.fact_level)
    FactKind.HOST -> stringResource(R.string.fact_host)
    FactKind.USER -> stringResource(R.string.fact_user)
    FactKind.DATABASE -> stringResource(R.string.fact_database)
    FactKind.ROLE -> stringResource(R.string.fact_role)
    FactKind.UPTIME -> stringResource(R.string.fact_uptime)
    FactKind.CONNECTIONS -> stringResource(R.string.fact_connections)
    FactKind.RUNNING -> stringResource(R.string.fact_running)
    FactKind.MAX_CONNECTIONS -> stringResource(R.string.fact_max_connections)
    FactKind.TLS -> stringResource(R.string.fact_tls)
    FactKind.READ_ONLY -> stringResource(R.string.fact_read_only)
    FactKind.TIME_ZONE -> stringResource(R.string.fact_time_zone)
    FactKind.CHARSET -> stringResource(R.string.fact_charset)
    FactKind.COLLATION -> stringResource(R.string.fact_collation)
    FactKind.DRIVER -> stringResource(R.string.fact_driver)
    null -> fact.label
}

@Composable
internal fun factValue(fact: PresentedFact): String = when (fact.kind) {
    FactKind.UPTIME -> fact.value.toLongOrNull()?.let { seconds ->
        val (days, hours, minutes) = ServerFactView.uptimeParts(seconds)
        when {
            days > 0 -> stringResource(R.string.fact_uptime_days, days, hours)
            hours > 0 -> stringResource(R.string.fact_uptime_hours, hours, minutes)
            else -> stringResource(R.string.fact_uptime_minutes, minutes)
        }
    } ?: fact.value
    FactKind.READ_ONLY -> stringResource(if (fact.flag == true) R.string.fact_yes else R.string.fact_no)
    FactKind.TLS -> when {
        fact.value.isNotEmpty() -> fact.value
        fact.flag == true -> stringResource(R.string.fact_tls_on)
        else -> stringResource(R.string.fact_tls_none)
    }
    FactKind.DRIVER -> stringResource(
        if (fact.value.equals("legacy", ignoreCase = true)) R.string.fact_driver_legacy else R.string.fact_driver_modern,
    )
    else -> fact.value
}
