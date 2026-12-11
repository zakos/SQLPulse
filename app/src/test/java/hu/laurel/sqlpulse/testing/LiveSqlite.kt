package hu.laurel.sqlpulse.testing

import android.content.Context
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import hu.laurel.sqlpulse.data.connection.CertificateStore
import hu.laurel.sqlpulse.data.connection.ConnectionRepository
import hu.laurel.sqlpulse.data.connection.LocalDatabaseFiles
import hu.laurel.sqlpulse.data.connection.SqliteWriteBack
import hu.laurel.sqlpulse.data.connection.WriteUnlockStore
import hu.laurel.sqlpulse.data.csv.CsvImporter
import hu.laurel.sqlpulse.data.db.ConnectionEntity
import hu.laurel.sqlpulse.data.db.SqlPulseDatabase
import hu.laurel.sqlpulse.data.export.ExportManager
import hu.laurel.sqlpulse.data.export.FullExporter
import hu.laurel.sqlpulse.data.query.QueryRepository
import hu.laurel.sqlpulse.data.schema.SchemaCacheRepository
import hu.laurel.sqlpulse.data.schema.SchemaRepository
import hu.laurel.sqlpulse.data.settings.Settings
import hu.laurel.sqlpulse.data.settings.SettingsRepository
import hu.laurel.sqlpulse.data.sql.QueryExecutor
import hu.laurel.sqlpulse.data.sql.RowEditor
import hu.laurel.sqlpulse.data.sql.SqlSessionManager
import hu.laurel.sqlpulse.data.sql.SqlSessionState
import hu.laurel.sqlpulse.data.sql.WriteGate
import hu.laurel.sqlpulse.data.writelog.WriteLogger
import hu.laurel.sqlpulse.net.NetworkStatus
import hu.laurel.sqlpulse.net.NetworkWatcher
import hu.laurel.sqlpulse.ssh.FailureLayer
import hu.laurel.sqlpulse.ssh.TunnelFailure
import hu.laurel.sqlpulse.ssh.TunnelManager
import hu.laurel.sqlpulse.ssh.TunnelState
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking

/**
 * The app's data layer wired by hand around a live SQLite-file session, the way it stands after
 * the user has tapped a file connection: a real [SqlSessionManager] opening a real JDBC session on
 * a file in the app's own storage, and the real executor, guards, write gate, write log, schema
 * reads, row editor, history and exports on top of it — on an in-memory Room database.
 *
 * Only the tunnel (there is none for a file, but the manager listens to it), the network and the
 * settings store are stand-ins. The tunnel is a plain flow, so a test opens the session by setting
 * it Active and loses it by setting it Failed, as the real tunnel manager would.
 *
 * Needs Robolectric (a Context for the files and resources). Close it in @After.
 */
class LiveSqlite : AutoCloseable {

    val context: Context = ApplicationProvider.getApplicationContext()
    val db: SqlPulseDatabase = TestDatabase.create()
    val keystore = FakeKeystore()
    val files = LocalDatabaseFiles(context)
    val connections = ConnectionRepository(
        context = context,
        connections = db.connections(),
        credentials = db.credentials(),
        sshCredentials = db.sshCredentials(),
        sshJumpCredentials = db.sshJumpCredentials(),
        knownHosts = db.knownHosts(),
        crypto = keystore.crypto,
        unlock = keystore.unlock,
        localFiles = files,
        io = Dispatchers.IO,
    )

    val tunnel = MutableStateFlow<TunnelState>(TunnelState.Disconnected)
    val tunnelManager: TunnelManager = mockk(relaxed = true) {
        every { state } returns tunnel
        every { hostKeyPrompt } returns MutableStateFlow(null)
        every { serverVersion } returns MutableStateFlow(null)
        // A reconnect attempt that cannot be made: the session stays lost until the test says so.
        every { reconnect() } returns false
    }
    val network = MutableStateFlow<NetworkStatus>(NetworkStatus.Available(1))
    private val networkWatcher: NetworkWatcher = mockk { every { state } returns network }

    /** Settings as a plain flow; the setters a view model calls change it, clamped like the store. */
    val settingsFlow = MutableStateFlow(Settings())
    val settings: SettingsRepository = mockk {
        every { this@mockk.settings } returns settingsFlow
        coEvery { setWriteLogDays(any()) } answers { settingsFlow.update { s -> s.copy(writeLogDays = firstArg<Int>().coerceIn(1, 3650)) } }
        coEvery { setDefaultRowLimit(any()) } answers { settingsFlow.update { s -> s.copy(defaultRowLimit = firstArg<Int>().coerceIn(10, 10_000)) } }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val sessions = SqlSessionManager(
        tunnelManager = tunnelManager,
        connections = connections,
        certificates = CertificateStore(context, Dispatchers.IO),
        localFiles = files,
        network = networkWatcher,
        io = Dispatchers.IO,
        scope = scope,
    )
    val writeUnlock = WriteUnlockStore()
    val writeLog = WriteLogger(sessions, db.writeLog(), settings, Dispatchers.IO)
    val executor = QueryExecutor(sessions, db.queryHistory(), settings, writeUnlock, writeLog, Dispatchers.IO)
    val schema = SchemaRepository(sessions)
    val schemaCache = SchemaCacheRepository(db, db.schemaCache(), schema, sessions)
    val writeGate = WriteGate(sessions, writeUnlock)
    val rowEditor = RowEditor(sessions, writeGate, writeLog)
    val queries = QueryRepository(db.queryHistory(), db.savedQueries(), Dispatchers.IO)
    val exports = ExportManager(context, Dispatchers.IO)
    val fullExporter = FullExporter(sessions, executor, exports, Dispatchers.IO)
    val importer = CsvImporter(context, sessions, writeGate, writeLog, Dispatchers.IO)
    val writeBack = SqliteWriteBack(files, sessions, writeLog, Dispatchers.IO)

    init {
        // FileProvider caches its roots per authority in a static map; Robolectric gives every
        // test a new data directory, so a root cached by an earlier test points somewhere else.
        FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
            .let { (it.get(null) as MutableMap<*, *>).clear() }
    }

    /**
     * Saves a file connection and writes its database: [script] is run, statement by statement,
     * on the copy the session will open.
     */
    fun save(
        name: String = "shop",
        readOnly: Boolean = false,
        environment: String = "DEVELOPMENT",
        color: String = "Blue",
        script: List<String> = SHOP,
    ): ConnectionEntity = runBlocking {
        val saved = connections.save(entity(name, readOnly, environment, color), password = null)
        val file = files.pathFor(saved.id)
        file.delete()
        SqliteFiles.open(file).use { c -> c.createStatement().use { s -> script.forEach(s::execute) } }
        saved
    }

    /**
     * Saves a file connection the way the editor does after the file picker: [script] is the
     * original, a document of a [DocumentsOnDisk] provider; the session opens the app's own copy of
     * it, which has a write-back baseline and the permission to write the original again.
     */
    fun saveFromDocument(
        name: String = "shop",
        environment: String = "DEVELOPMENT",
        script: List<String> = SHOP,
    ): ConnectionEntity = runBlocking {
        DocumentsOnDisk.install(File(context.cacheDir, "documents"))
        val original = File(DocumentsOnDisk.directory, "$name.db").apply { delete() }
        SqliteFiles.open(original).use { c -> c.createStatement().use { s -> script.forEach(s::execute) } }
        val uri = DocumentsOnDisk.uriOf("$name.db")
        val saved = connections.save(entity(name, false, environment, "Blue").copy(fileUri = uri.toString()), password = null)
        val staged = files.stage(uri)
        files.commit(staged.file, saved.id, staged.source)
        files.rememberAccess(uri)
        saved
    }

    /** The picked original of a [saveFromDocument] connection. */
    fun original(connection: ConnectionEntity): File = File(DocumentsOnDisk.directory, connection.fileName!!)

    private fun entity(name: String, readOnly: Boolean, environment: String, color: String) = ConnectionEntity(
        name = name, color = color, useSshTunnel = false, sshHost = "", sshUser = "", sshKeyId = null,
        dbHost = "", dbPort = 0, database = "main", dbUser = "", engine = "SQLITE",
        readOnly = readOnly, environment = environment, fileName = "$name.db",
    )

    /** Opens the session the way the tunnel manager's Active state does, and waits until it is ready. */
    fun connect(connection: ConnectionEntity): ConnectionEntity {
        tunnel.value = TunnelState.Active(connection.id, "", 0, System.currentTimeMillis(), tunnelled = false)
        runBlocking {
            val state = kotlinx.coroutines.withTimeout(15_000) {
                sessions.state.first { it is SqlSessionState.Ready || it is SqlSessionState.Failed }
            }
            check(state is SqlSessionState.Ready) { "the session did not open: $state" }
        }
        return connection
    }

    /** The network dropped under the session: it is Lost, and stays so (no reconnect succeeds). */
    fun lose(connection: ConnectionEntity) {
        tunnel.value = TunnelState.Failed(connection.id, TunnelFailure(FailureLayer.SSH_NETWORK, "network"))
        runBlocking {
            kotlinx.coroutines.withTimeout(15_000) { sessions.state.first { it is SqlSessionState.Lost } }
        }
    }

    /** The user disconnected. */
    fun disconnect() {
        tunnel.value = TunnelState.Disconnected
        runBlocking {
            kotlinx.coroutines.withTimeout(15_000) { sessions.state.first { it == SqlSessionState.Closed } }
        }
    }

    fun file(connection: ConnectionEntity): File = files.pathFor(connection.id)

    /** Reads one value straight from the file, past every layer of the app. */
    fun count(connection: ConnectionEntity, sql: String, file: File = file(connection)): Long = SqliteFiles.open(file).use { c ->
        c.createStatement().use { s -> s.executeQuery(sql).use { it.next(); it.getLong(1) } }
    }

    fun text(connection: ConnectionEntity, sql: String): String? = SqliteFiles.open(file(connection)).use { c ->
        c.createStatement().use { s -> s.executeQuery(sql).use { if (it.next()) it.getString(1) else null } }
    }

    /** Changes the file behind the app's back, as another program would. */
    fun execute(connection: ConnectionEntity, sql: String) = SqliteFiles.open(file(connection)).use { c ->
        c.createStatement().use { it.execute(sql) }
    }

    override fun close() {
        tunnel.value = TunnelState.Disconnected
        runCatching {
            runBlocking { kotlinx.coroutines.withTimeout(5_000) { sessions.state.first { it == SqlSessionState.Closed } } }
        }
        scope.cancel()
        db.close()
    }

    companion object {
        /** A small shop: customers, their orders (with a foreign key), and a table with no key. */
        val SHOP = listOf(
            "CREATE TABLE customer(id INTEGER PRIMARY KEY, name TEXT NOT NULL, city TEXT)",
            "CREATE TABLE orders(id INTEGER PRIMARY KEY, customer_id INTEGER REFERENCES customer(id), total REAL, note TEXT)",
            "CREATE TABLE tag(label TEXT)",
            "INSERT INTO customer(id, name, city) VALUES (1, 'Anna', 'Budapest'), (2, 'Béla', 'Szeged'), (3, 'Cecil', 'Budapest')",
            "INSERT INTO orders(id, customer_id, total, note) VALUES (10, 1, 12.5, 'first'), (11, 1, 7.0, NULL), (12, 2, 99.9, 'big')",
            "INSERT INTO tag(label) VALUES ('red'), ('blue')",
        )
    }
}
