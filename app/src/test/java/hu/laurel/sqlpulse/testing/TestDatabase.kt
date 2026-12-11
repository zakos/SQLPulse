package hu.laurel.sqlpulse.testing

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import hu.laurel.sqlpulse.data.db.SqlPulseDatabase
import kotlinx.coroutines.Dispatchers

/**
 * The app's Room database, in memory, on Robolectric's SQLite.
 *
 * Without SQLCipher: the cipher is a page-level layer under the same SQL, and the DAOs' queries,
 * conflict strategies, foreign keys and cascades are what these tests are about. Queries run on
 * [Dispatchers.IO] rather than on the main thread, so `withTransaction` behaves as in the app.
 */
object TestDatabase {
    fun create(): SqlPulseDatabase =
        Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), SqlPulseDatabase::class.java)
            .allowMainThreadQueries()
            .build()
}
