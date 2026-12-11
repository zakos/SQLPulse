package hu.laurel.sqlpulse.ui.connections

import androidx.lifecycle.SavedStateHandle
import hu.laurel.sqlpulse.R
import hu.laurel.sqlpulse.data.connection.ConnectionEnvironment
import hu.laurel.sqlpulse.data.db.ConnectionEntity
import hu.laurel.sqlpulse.data.keys.SshKeyRepository
import hu.laurel.sqlpulse.data.sql.SslMode
import hu.laurel.sqlpulse.data.sql.dialect.DatabaseEngine
import hu.laurel.sqlpulse.ssh.SshAuthMethod
import hu.laurel.sqlpulse.testing.DocumentsOnDisk
import hu.laurel.sqlpulse.testing.LiveSqlite
import hu.laurel.sqlpulse.testing.MainDispatcherRule
import hu.laurel.sqlpulse.testing.SqliteFiles
import hu.laurel.sqlpulse.testing.awaitUntil
import hu.laurel.sqlpulse.testing.clearForTest
import hu.laurel.sqlpulse.testing.settle
import io.mockk.coVerify
import io.mockk.verify
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The connection editor: what it saves (and the passwords it seals), the production policy and
 * the read-only offer, the TLS default that follows the tunnel, the SQLite file picker and copy,
 * writing a changed copy back, and the test-connection round trip through the tunnel manager.
 */
@RunWith(RobolectricTestRunner::class)
class ConnectionEditorViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    private lateinit var live: LiveSqlite
    private lateinit var keys: SshKeyRepository
    private val created = mutableListOf<ConnectionEditorViewModel>()

    @Before
    fun setUp() {
        live = LiveSqlite()
        keys = SshKeyRepository(live.context, live.db.sshKeys(), live.keystore.crypto, live.keystore.unlock, Dispatchers.IO)
        DocumentsOnDisk.install(File(live.context.cacheDir, "picked"))
    }

    @After
    fun tearDown() {
        created.forEach { it.clearForTest() }
        live.close()
    }

    private fun editor(connectionId: Long = 0): ConnectionEditorViewModel = ConnectionEditorViewModel(
        savedStateHandle = SavedStateHandle(if (connectionId == 0L) emptyMap() else mapOf("connectionId" to connectionId)),
        context = live.context,
        certificateStore = hu.laurel.sqlpulse.data.connection.CertificateStore(live.context, Dispatchers.IO),
        connections = live.connections,
        keyRepository = keys,
        tunnelManager = live.tunnelManager,
        localFiles = live.files,
        writeBack = live.writeBack,
        io = Dispatchers.IO,
    ).also(created::add)

    private fun TestScope.form(vm: ConnectionEditorViewModel): ConnectionForm {
        runCurrent()
        return vm.form.value
    }

    private fun TestScope.saveAndWait(vm: ConnectionEditorViewModel): Long {
        var saved = 0L
        vm.save { saved = it }
        awaitUntil(message = "the save") { saved != 0L || vm.error.value != null }
        assertNull(vm.error.value)
        return saved
    }

    private fun stored(id: Long): ConnectionEntity = runBlocking { live.connections.byId(id)!! }

    private val directMysql: (ConnectionForm) -> ConnectionForm = {
        it.copy(
            name = " Reporting ", useSsh = false, sslMode = SslMode.REQUIRED,
            dbHost = "db.example", dbPort = "3307", database = "shop", dbUser = "app",
            password = "s3cret", passwordTouched = true,
        )
    }

    @Test
    fun `an incomplete form is not saved`() = runTest(main.dispatcher) {
        val vm = editor()
        assertFalse(form(vm).canSave)
        vm.save { error("must not save") }
        settle()
        assertTrue(runBlocking { live.db.connections().byId(1) } == null)
    }

    @Test
    fun `a direct connection is saved trimmed, with its password sealed behind the keystore`() = runTest(main.dispatcher) {
        val vm = editor()
        vm.update(directMysql)
        assertTrue(form(vm).canSave)
        val id = saveAndWait(vm)

        val entity = stored(id)
        assertEquals("Reporting", entity.name)
        assertFalse(entity.useSshTunnel)
        assertEquals(3307, entity.dbPort)
        assertEquals("REQUIRED", entity.sslMode)
        assertEquals("MYSQL", entity.engine)
        assertTrue(entity.readOnly)
        assertEquals("s3cret", runBlocking { live.connections.password(id, entity.name) }!!.concatToString())
    }

    @Test
    fun `an opened connection shows a placeholder password, and saving without touching it keeps the stored one`() = runTest(main.dispatcher) {
        val id = saveAndWait(editor().apply { update(directMysql) })

        val vm = editor(id)
        awaitUntil { form(vm).id == id }
        val loaded = form(vm)
        assertEquals("Reporting", loaded.name)
        assertEquals("3307", loaded.dbPort)
        assertTrue("a stored password is shown as dots", loaded.password.isNotEmpty())
        assertFalse(loaded.passwordTouched)

        vm.update { it.copy(database = "shop2") }
        assertEquals(id, saveAndWait(vm))
        assertEquals("shop2", stored(id).database)
        assertEquals("s3cret", runBlocking { live.connections.password(id, "Reporting") }!!.concatToString())

        vm.update { it.copy(password = "", passwordTouched = true) }
        saveAndWait(vm)
        assertFalse("an emptied field clears it", runBlocking { live.connections.hasPassword(id) })
    }

    @Test
    fun `production refuses a connection the network can read, and says which rule`() = runTest(main.dispatcher) {
        val vm = editor()
        vm.update { directMysql(it).copy(sslMode = SslMode.DISABLED, environment = ConnectionEnvironment.PRODUCTION) }
        vm.save { error("must not save") }
        runCurrent()
        assertEquals(live.context.getString(R.string.policy_unprotected), vm.error.value)

        vm.update { it.copy(sslMode = SslMode.VERIFY_IDENTITY, caCertificate = "ca.pem", queryTimeout = "3600") }
        vm.save { error("must not save") }
        runCurrent()
        assertTrue(vm.error.value!!, vm.error.value!!.contains("3600"))
    }

    @Test
    fun `marking a writable connection as production offers to make it read-only`() = runTest(main.dispatcher) {
        val vm = editor()
        vm.update { it.copy(readOnly = false) }
        vm.setEnvironment(ConnectionEnvironment.PRODUCTION)
        assertTrue(vm.readOnlyOffer.value)
        vm.acceptReadOnlyOffer()
        assertFalse(vm.readOnlyOffer.value)
        assertTrue(form(vm).readOnly)

        vm.update { it.copy(readOnly = false) }
        vm.setEnvironment(ConnectionEnvironment.PRODUCTION)
        assertFalse("already production: no second offer", vm.readOnlyOffer.value)
        vm.setEnvironment(ConnectionEnvironment.TEST)
        vm.setEnvironment(ConnectionEnvironment.PRODUCTION)
        vm.dismissReadOnlyOffer()
        assertFalse(form(vm).readOnly)
    }

    @Test
    fun `switching the tunnel moves the TLS default, but not a mode the user chose`() = runTest(main.dispatcher) {
        val vm = editor()
        assertEquals(SslMode.defaultFor(true), form(vm).sslMode)
        vm.setUseSsh(false)
        assertEquals(SslMode.VERIFY_IDENTITY, form(vm).sslMode)
        vm.setUseSsh(true)
        assertEquals(SslMode.DISABLED, form(vm).sslMode)

        vm.update { it.copy(sslMode = SslMode.REQUIRED) }
        vm.setUseSsh(false)
        assertEquals(SslMode.REQUIRED, form(vm).sslMode)
    }

    @Test
    fun `a tunnelled connection with a key is saved, and testing it opens the tunnel`() = runTest(main.dispatcher) {
        val key = runBlocking { keys.generate("phone") }
        val vm = editor()
        vm.update {
            it.copy(
                name = "Tunnelled", sshHost = "bastion", sshUser = "ops", sshAuthMethod = SshAuthMethod.KEY,
                dbHost = "10.0.0.5", database = "app", dbUser = "app",
            )
        }
        assertFalse("a key tunnel needs a key", form(vm).canSave)
        vm.update { it.copy(sshKeyId = key.id, jumpHost = "edge", jumpUser = "") }
        assertFalse("a jump host needs a user", form(vm).canSave)
        vm.update { it.copy(jumpUser = "edge-ops") }
        assertTrue(form(vm).canSave)

        vm.test()
        awaitUntil { runBlocking { live.db.connections().observeAll().first() }.isNotEmpty() }
        settle()
        val entity = runBlocking { live.db.connections().observeAll().first() }.single()
        verify { live.tunnelManager.connect(entity.id) }
        assertTrue(entity.useSshTunnel)
        assertEquals(key.id, entity.sshKeyId)
        assertEquals("edge", entity.sshJumpHost)
        assertNull("the jump host shares the credential", entity.sshJumpAuthMethod)

        vm.stopTest()
        vm.acceptHostKey()
        vm.rejectHostKey()
        verify { live.tunnelManager.disconnect() }
        verify { live.tunnelManager.acceptHostKey() }
        verify { live.tunnelManager.rejectHostKey() }
        vm.update { it.copy(sshHost = "bastion", sshPort = "2222") }
        vm.forgetHostKey()
        runCurrent()
        coVerify { live.tunnelManager.forgetHostKey("bastion", 2222) }
    }

    @Test
    fun `a jump host with a password of its own seals that password separately`() = runTest(main.dispatcher) {
        val vm = editor()
        vm.update {
            it.copy(
                name = "Two hops", sshHost = "inner", sshUser = "ops", sshAuthMethod = SshAuthMethod.PASSWORD,
                sshPassword = "inner-pw", sshPasswordTouched = true, jumpHost = "outer", jumpUser = "edge",
                jumpSeparateCredential = true, jumpAuthMethod = SshAuthMethod.PASSWORD,
                jumpPassword = "outer-pw", jumpPasswordTouched = true,
                dbHost = "db", database = "app", dbUser = "app",
            )
        }
        val id = saveAndWait(vm)
        assertEquals("PASSWORD", stored(id).sshJumpAuthMethod)
        assertEquals("inner-pw", runBlocking { live.connections.sshPassword(id, "Two hops") }!!.concatToString())
        assertEquals("outer-pw", runBlocking { live.connections.jumpSshPassword(id, "Two hops") }!!.concatToString())
    }

    @Test
    fun `a certificate that is not PEM is refused, a PEM one is kept and offered again`() = runTest(main.dispatcher) {
        val vm = editor()
        File(DocumentsOnDisk.directory, "junk.crt").writeText("not a certificate")
        vm.importCertificate(DocumentsOnDisk.uriOf("junk.crt"), "junk.crt")
        awaitUntil { vm.error.value != null }
        assertEquals(live.context.getString(R.string.error_certificate_invalid), vm.error.value)
        assertNull(form(vm).caCertificate)

        File(DocumentsOnDisk.directory, "ca.crt").writeText("-----BEGIN CERTIFICATE-----\nMIIB\n-----END CERTIFICATE-----\n")
        vm.importCertificate(DocumentsOnDisk.uriOf("ca.crt"), "ca.crt")
        awaitUntil { form(vm).caCertificate != null }
        assertTrue(form(vm).caCertificate!! in vm.availableCertificates)
        vm.clearCertificate()
        assertNull(form(vm).caCertificate)
    }

    @Test
    fun `a picked sqlite file is copied, names the connection, and the copy is claimed on save`() = runTest(main.dispatcher) {
        SqliteFiles.create(File(DocumentsOnDisk.directory, "inventory.sqlite"), rows = 4)
        val vm = editor()
        vm.setEngine(DatabaseEngine.SQLITE)
        assertFalse(form(vm).canSave)

        vm.chooseFile(DocumentsOnDisk.uriOf("inventory.sqlite"))
        awaitUntil { form(vm).fileStaged != null }
        val picked = form(vm)
        assertEquals("inventory", picked.name)
        assertEquals("inventory.sqlite", picked.fileName)
        assertTrue(picked.fileSize!! > 0)
        assertTrue(picked.fileCanWrite)
        assertTrue(picked.canSave)
        val staged = File(picked.fileStaged!!)
        assertTrue(staged.isFile)

        val id = saveAndWait(vm)
        assertNull(form(vm).fileStaged)
        val entity = stored(id)
        assertEquals("SQLITE", entity.engine)
        assertFalse("a file has nothing to tunnel to", entity.useSshTunnel)
        assertEquals(DocumentsOnDisk.uriOf("inventory.sqlite").toString(), entity.fileUri)
        assertEquals(4, SqliteFiles.count(live.files.pathFor(id)))
        assertFalse(staged.exists())
    }

    @Test
    fun `a file that is not a database, or is empty, is refused with its own sentence`() = runTest(main.dispatcher) {
        val vm = editor()
        vm.setEngine(DatabaseEngine.SQLITE)
        File(DocumentsOnDisk.directory, "notes.txt").writeText("hello, this is text and not SQLite at all")
        vm.chooseFile(DocumentsOnDisk.uriOf("notes.txt"))
        awaitUntil { vm.error.value != null }
        assertEquals(live.context.getString(R.string.sqlite_error_not_database), vm.error.value)
        assertFalse(form(vm).fileBusy)
        assertNull(form(vm).fileStaged)

        File(DocumentsOnDisk.directory, "empty.db").writeBytes(ByteArray(0))
        vm.chooseFile(DocumentsOnDisk.uriOf("empty.db"))
        awaitUntil { vm.error.value == live.context.getString(R.string.sqlite_error_empty) }
    }

    @Test
    fun `leaving the editor without saving throws the copy away`() = runTest(main.dispatcher) {
        SqliteFiles.create(File(DocumentsOnDisk.directory, "scratch.db"))
        val vm = editor()
        vm.setEngine(DatabaseEngine.SQLITE)
        vm.chooseFile(DocumentsOnDisk.uriOf("scratch.db"))
        awaitUntil { form(vm).fileStaged != null }
        val staged = File(form(vm).fileStaged!!)
        assertTrue(staged.isFile)

        vm.clearForTest()
        assertFalse(staged.exists())
    }

    @Test
    fun `a changed copy is written back from the editor, and a changed original asks first`() = runTest(main.dispatcher) {
        val connection = live.saveFromDocument()
        Thread.sleep(1100)
        live.execute(connection, "INSERT INTO tag(label) VALUES ('phone')")

        val vm = editor(connection.id)
        awaitUntil { form(vm).id == connection.id }
        assertTrue(form(vm).fileDirty)
        assertTrue(form(vm).fileCanWrite)

        // Someone changed the original too.
        Thread.sleep(1100)
        SqliteFiles.open(live.original(connection)).use { c -> c.createStatement().use { it.execute("INSERT INTO tag(label) VALUES ('desk')") } }
        vm.writeBackToOriginal()
        awaitUntil { vm.writeBackPrompt.value is WriteBackPrompt.Changed }
        assertEquals(2L + 1, live.count(connection, "SELECT COUNT(*) FROM tag", live.original(connection)))

        vm.writeBackOverwrite()
        awaitUntil { vm.writeBackPrompt.value is WriteBackPrompt.Done }
        assertFalse(form(vm).fileDirty)
        assertEquals(1L, live.count(connection, "SELECT COUNT(*) FROM tag WHERE label = 'phone'", live.original(connection)))
        vm.writeBackDismiss()
        assertNull(vm.writeBackPrompt.value)
    }

    @Test
    fun `the port follows the engine until the user types one`() = runTest(main.dispatcher) {
        val vm = editor()
        vm.setEngine(DatabaseEngine.POSTGRESQL)
        assertEquals("5432", form(vm).dbPort)
        vm.update { it.copy(dbPort = "6543") }
        vm.setEngine(DatabaseEngine.SQLSERVER)
        assertEquals("6543", form(vm).dbPort)
        assertNotNull(vm.keys)
    }
}
