package hu.laurel.sqlpulse.data.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import hu.laurel.sqlpulse.testing.NativeSqlite
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.SQLiteMode

/**
 * A version 1 database upgraded by Room itself, through [Migrations.ALL], to the current version.
 *
 * MigrationSqlTest runs the same statements on sqlite-jdbc and checks the data; what it cannot
 * check is the thing Room checks on open: that the migrated tables match the entities column for
 * column (type, nullability, primary key, default value, foreign keys, indices). A mismatch there
 * is a crash on the first start after an update, on every phone that had the old version, so
 * this opens the database the way the app does and lets Room's own validation judge it.
 *
 * On the native SQLite: the migrations use `ALTER TABLE … RENAME COLUMN` (SQLCipher's SQLite has
 * it), which the legacy engine the other Robolectric tests use is too old to parse.
 */
@RunWith(RobolectricTestRunner::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@Category(NativeSqlite::class)
class RoomMigrationTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val name = "migration-test.db"

    @Before
    fun createVersionOne() {
        context.deleteDatabase(name)
        val file = context.getDatabasePath(name).apply { parentFile?.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            SchemaV1.STATEMENTS.forEach(db::execSQL)
            // Rows from the version 1 app, so the upgrade has something to carry.
            db.execSQL(
                "INSERT INTO ssh_key (id, name, algorithm, bits, fingerprint, materialFormat, sealedPrivateKey, publicKey, createdAt) " +
                    "VALUES (1, 'k', 'ED25519', 256, 'SHA256:x', 'ED25519_SEED', x'00', 'ssh-ed25519 AAAA', 1)",
            )
            db.execSQL(
                SchemaV1.INSERT_CONNECTION,
                arrayOf<Any?>(7, "reporting", "TEAL", "bastion.example.org", 2222, "deploy", 1, "10.0.0.7", 3307, "reporting", "ro", 1, 5),
            )
            db.version = 1
        }
    }

    @After
    fun cleanUp() {
        context.deleteDatabase(name)
    }

    @Test
    fun `version 1 opens as the current version and Room accepts every table`() = runBlocking {
        val db = Room.databaseBuilder(context, SqlPulseDatabase::class.java, name)
            .addMigrations(*Migrations.ALL)
            .allowMainThreadQueries()
            .build()
        try {
            // Opening is where Room validates; any query forces it.
            val keys = db.sshKeys().observeAll().first()
            assertEquals(listOf("k"), keys.map { it.name })
            // The last migration ends where @Database says the schema is; Room would not open otherwise.
            assertEquals(Migrations.ALL.maxOf { it.endVersion }, db.openHelper.readableDatabase.version)
            val connection = db.connections().byId(7)!!
            assertEquals("bastion.example.org", connection.sshHost)
            assertEquals(1L, connection.sshKeyId)
            assertEquals("MYSQL", connection.engine)
            assertNull(db.connections().byId(1))
            // Every DAO table is reachable after the upgrade.
            assertEquals(0, db.schemaCache().databasesWithTables(1).size)
            assertEquals(emptyList<WriteLogEntity>(), db.writeLog().observeAll().first())
        } finally {
            db.close()
        }
    }
}
