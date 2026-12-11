package hu.laurel.sqlpulse.testing

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException
import org.robolectric.Robolectric

/**
 * A stand-in for a Storage Access Framework provider (Downloads, Drive, a USB stick): files in one
 * directory, served as `content://` documents with the columns the app asks a picked document for
 * (name, size, last-modified). Under Robolectric a `content://` URI only resolves through a
 * registered provider, and only then does the app's real ContentResolver code run.
 *
 * [reportStat] false makes it answer like a provider that knows neither size nor time.
 */
class DocumentsOnDisk : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor {
        val file = fileOf(uri)
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(columns).apply {
            if (file.isFile) {
                addRow(
                    columns.map { column ->
                        when (column) {
                            OpenableColumns.DISPLAY_NAME -> file.name
                            OpenableColumns.SIZE -> if (reportStat) file.length() else null
                            DocumentsContract.Document.COLUMN_LAST_MODIFIED -> if (reportStat) file.lastModified() else null
                            else -> null
                        }
                    },
                )
            }
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (refuseWrites && mode.contains('w')) throw FileNotFoundException("read-only provider")
        val file = fileOf(uri)
        if (!mode.contains('w') && !file.isFile) throw FileNotFoundException(uri.toString())
        if (mode.contains('t')) file.writeBytes(ByteArray(0))
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
    }

    override fun getType(uri: Uri): String = "application/vnd.sqlite3"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int = 0

    companion object {
        const val AUTHORITY = "hu.laurel.sqlpulse.test.documents"

        lateinit var directory: File
        var reportStat = true
        var refuseWrites = false

        /** Registers the provider over [dir]; call in @Before, under Robolectric. */
        fun install(dir: File) {
            directory = dir.apply { mkdirs() }
            reportStat = true
            refuseWrites = false
            Robolectric.setupContentProvider(DocumentsOnDisk::class.java, AUTHORITY)
        }

        fun uriOf(name: String): Uri = Uri.parse("content://$AUTHORITY/$name")

        private fun fileOf(uri: Uri) = File(directory, uri.lastPathSegment!!)
    }
}
