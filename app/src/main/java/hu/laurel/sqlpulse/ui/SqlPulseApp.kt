package hu.laurel.sqlpulse.ui

import android.net.Uri
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.IntOffset
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import hu.laurel.sqlpulse.data.sql.dialect.EngineFeature
import hu.laurel.sqlpulse.ui.engine.EngineFeaturesViewModel
import hu.laurel.sqlpulse.ui.engine.EngineGate
import hu.laurel.sqlpulse.ui.engine.LocalEngineFeatures
import hu.laurel.sqlpulse.data.shortcuts.ShortcutRequest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import hu.laurel.sqlpulse.ui.connections.ConnectionEditorScreen
import hu.laurel.sqlpulse.ui.connections.ConnectionListScreen
import hu.laurel.sqlpulse.ui.backup.BackupScreen
import hu.laurel.sqlpulse.ui.keys.KeyStoreScreen
import hu.laurel.sqlpulse.ui.map.SchemaMapScreen
import hu.laurel.sqlpulse.ui.pulse.PulseScreen
import hu.laurel.sqlpulse.data.alerts.AlertRequests
import kotlinx.coroutines.flow.MutableStateFlow
import hu.laurel.sqlpulse.ui.query.QueryEditorScreen
import hu.laurel.sqlpulse.ui.search.DatabaseSearchScreen
import hu.laurel.sqlpulse.ui.settings.SettingsScreen
import hu.laurel.sqlpulse.ui.schema.SchemaBrowserScreen
import hu.laurel.sqlpulse.ui.schemadiff.SchemaDiffScreen
import hu.laurel.sqlpulse.ui.server.ServerScreen
import hu.laurel.sqlpulse.ui.settings.KeyBarSettingsScreen
import hu.laurel.sqlpulse.ui.storage.StorageScreen
import hu.laurel.sqlpulse.ui.writelog.WriteLogScreen
import hu.laurel.sqlpulse.ui.schema.TableDetailScreen

/**
 * How far a screen travels when it comes or goes, as a divisor of the width: a tenth, enough to say
 * which way the user went without sweeping the whole data grid across the screen.
 */
private const val NAV_SLIDE_FRACTION = 10

object Routes {
    const val CONNECTIONS = "connections"
    const val KEYS = "keys"
    const val EDITOR = "editor/{connectionId}"
    const val SCHEMA = "schema"
    const val QUERY = "query"
    const val SETTINGS = "settings"
    const val SERVER = "server"
    const val PULSE = "pulse"
    const val MAP = "map"
    const val BACKUP = "backup"
    const val SEARCH = "search"
    const val SCHEMA_DIFF = "schema-diff"
    const val STORAGE = "storage"
    const val WRITE_LOG = "write_log"
    const val KEY_BAR = "key_bar"
    const val TABLE = "table/{database}/{table}"

    fun editor(connectionId: Long) = "editor/$connectionId"

    fun table(database: String, table: String) =
        "table/${Uri.encode(database)}/${Uri.encode(table)}"
}

@Composable
fun SqlPulseApp(connectRequests: Flow<ShortcutRequest?> = emptyFlow(), alertRequests: AlertRequests? = null) {
    val navController = rememberNavController()

    // A launcher shortcut lands on the list, wherever the user was; the list then does the connecting.
    LaunchedEffect(connectRequests) {
        connectRequests.filterNotNull().collect { navController.popBackStack(Routes.CONNECTIONS, false) }
    }

    // A tapped alert notification: this host only exists after the unlock, so the request waits for it.
    val openPulse by (alertRequests?.pending ?: MutableStateFlow(false)).collectAsStateWithLifecycle()
    LaunchedEffect(openPulse) {
        if (openPulse) {
            alertRequests?.consume()
            navController.navigate(Routes.PULSE) { launchSingleTop = true }
        }
    }

    // What the open connection's engine can do; every screen below reads it to hide what it cannot
    // (MySQL, and no connection at all, mean everything).
    val engineFeatures by hiltViewModel<EngineFeaturesViewModel>().features.collectAsStateWithLifecycle()

    // A short shared-axis step between screens on the expressive motion scheme's springs: forward
    // slides in from the end, back returns from the start. The pop pair is what the predictive
    // back gesture scrubs through, so the screen underneath is already in place as the thumb moves.
    val motion = MaterialTheme.motionScheme
    val slide = motion.defaultSpatialSpec<IntOffset>()
    val fade = motion.defaultEffectsSpec<Float>()

    CompositionLocalProvider(LocalEngineFeatures provides engineFeatures) {
    NavHost(
        navController = navController,
        startDestination = Routes.CONNECTIONS,
        enterTransition = { slideInHorizontally(slide) { it / NAV_SLIDE_FRACTION } + fadeIn(fade) },
        exitTransition = { slideOutHorizontally(slide) { -it / NAV_SLIDE_FRACTION } + fadeOut(fade) },
        popEnterTransition = { slideInHorizontally(slide) { -it / NAV_SLIDE_FRACTION } + fadeIn(fade) },
        popExitTransition = { slideOutHorizontally(slide) { it / NAV_SLIDE_FRACTION } + fadeOut(fade) },
    ) {
        composable(Routes.CONNECTIONS) {
            ConnectionListScreen(
                onCreate = { navController.navigate(Routes.editor(0)) },
                onEdit = { id -> navController.navigate(Routes.editor(id)) },
                onOpenKeyStore = { navController.navigate(Routes.KEYS) },
                onOpenSchema = { navController.navigate(Routes.SCHEMA) },
                onOpenQuery = { navController.navigate(Routes.QUERY) },
                onOpenSettings = { navController.navigate(Routes.SETTINGS) },
                onOpenSchemaDiff = { navController.navigate(Routes.SCHEMA_DIFF) },
            )
        }

        composable(Routes.SCHEMA_DIFF) {
            SchemaDiffScreen(onBack = { navController.popBackStack() })
        }

        composable(
            route = Routes.EDITOR,
            arguments = listOf(navArgument("connectionId") { type = NavType.LongType }),
        ) {
            ConnectionEditorScreen(
                onBack = { navController.popBackStack() },
                onOpenKeyStore = { navController.navigate(Routes.KEYS) },
            )
        }

        composable(Routes.KEYS) {
            KeyStoreScreen(onBack = { navController.popBackStack() })
        }

        composable(Routes.SERVER) {
            EngineGate(EngineFeature.SERVER_ACTIVITY, onBack = { navController.popBackStack() }) {
                ServerScreen(
                    onBack = { navController.popBackStack() },
                    onOpenQuery = { navController.navigate(Routes.QUERY) },
                )
            }
        }

        composable(Routes.PULSE) {
            EngineGate(EngineFeature.PULSE, onBack = { navController.popBackStack() }) {
                PulseScreen(onBack = { navController.popBackStack() })
            }
        }

        composable(Routes.BACKUP) {
            BackupScreen(onBack = { navController.popBackStack() })
        }

        composable(Routes.MAP) {
            EngineGate(EngineFeature.SCHEMA_MAP, onBack = { navController.popBackStack() }) {
                SchemaMapScreen(
                    onBack = { navController.popBackStack() },
                    onOpenTable = { database, table ->
                        navController.navigate(Routes.table(database, table))
                    },
                )
            }
        }

        composable(Routes.SEARCH) {
            EngineGate(EngineFeature.DATABASE_SEARCH, onBack = { navController.popBackStack() }) {
                DatabaseSearchScreen(
                    onBack = { navController.popBackStack() },
                    onOpenTable = { database, table ->
                        navController.navigate(Routes.table(database, table))
                    },
                )
            }
        }

        composable(Routes.STORAGE) {
            EngineGate(EngineFeature.STORAGE, onBack = { navController.popBackStack() }) {
                StorageScreen(
                    onBack = { navController.popBackStack() },
                    onOpenTable = { database, table ->
                        navController.navigate(Routes.table(database, table))
                    },
                )
            }
        }

        composable(Routes.SETTINGS) {
            SettingsScreen(
                onBack = { navController.popBackStack() },
                onOpenKeyStore = { navController.navigate(Routes.KEYS) },
                onOpenBackup = { navController.navigate(Routes.BACKUP) },
                onOpenWriteLog = { navController.navigate(Routes.WRITE_LOG) },
                onOpenKeyBar = { navController.navigate(Routes.KEY_BAR) },
            )
        }

        composable(Routes.KEY_BAR) {
            KeyBarSettingsScreen(onBack = { navController.popBackStack() })
        }

        composable(Routes.WRITE_LOG) {
            WriteLogScreen(onBack = { navController.popBackStack() })
        }

        composable(Routes.QUERY) {
            QueryEditorScreen(onBack = { navController.popBackStack() })
        }

        composable(Routes.SCHEMA) {
            SchemaBrowserScreen(
                onBack = { navController.popBackStack() },
                onOpenQuery = { navController.navigate(Routes.QUERY) },
                onOpenServer = { navController.navigate(Routes.SERVER) },
                onOpenPulse = { navController.navigate(Routes.PULSE) },
                onOpenMap = { navController.navigate(Routes.MAP) },
                onOpenSearch = { navController.navigate(Routes.SEARCH) },
                onOpenStorage = { navController.navigate(Routes.STORAGE) },
                onOpenTable = { database, table ->
                    navController.navigate(Routes.table(database, table))
                },
            )
        }

        composable(
            route = Routes.TABLE,
            arguments = listOf(
                navArgument("database") { type = NavType.StringType },
                navArgument("table") { type = NavType.StringType },
            ),
        ) {
            TableDetailScreen(
                onBack = { navController.popBackStack() },
                onOpenTable = { database, table ->
                    navController.navigate(Routes.table(database, table))
                },
            )
        }
    }
    }
}
