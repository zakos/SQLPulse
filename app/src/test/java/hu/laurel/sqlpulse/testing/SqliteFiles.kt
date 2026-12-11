package hu.laurel.sqlpulse.testing

import java.io.File
import java.sql.Connection
import java.util.Properties

/** Real SQLite database files for tests, made through the same driver the app opens them with. */
object SqliteFiles {

    fun open(file: File): Connection =
        org.sqlite.JDBC().connect("jdbc:sqlite:${file.absolutePath}", Properties())!!

    /** A database with one table `t(id, name)` and [rows] rows. */
    fun create(file: File, rows: Int = 3, wal: Boolean = false): File {
        file.parentFile?.mkdirs()
        open(file).use { c ->
            c.createStatement().use { s ->
                if (wal) s.execute("PRAGMA journal_mode=WAL")
                s.execute("CREATE TABLE t(id INTEGER PRIMARY KEY, name TEXT)")
                (1..rows).forEach { s.execute("INSERT INTO t(name) VALUES ('row $it')") }
            }
        }
        return file
    }

    fun count(file: File): Int = open(file).use { c ->
        c.createStatement().use { s -> s.executeQuery("SELECT COUNT(*) FROM t").use { it.next(); it.getInt(1) } }
    }

    fun insert(file: File, name: String) = open(file).use { c ->
        c.createStatement().use { it.execute("INSERT INTO t(name) VALUES ('$name')") }
    }
}
