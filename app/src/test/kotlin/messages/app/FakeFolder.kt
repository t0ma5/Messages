package messages.app

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.File
import java.util.TreeMap
import org.robolectric.Robolectric

// Stands in for the folder that the user has chosen. The name of a file is also its number.
class FakeFolder : ContentProvider() {
    companion object {
        private const val NAME = "test.folder"
        const val TREE = "content://$NAME/tree/root"
        val files = TreeMap<String, File>()
        val types = HashMap<String, String>()

        fun install() {
            files.clear()
            types.clear()
            Robolectric.buildContentProvider(FakeFolder::class.java).create(NAME)
        }
    }

    override fun onCreate() = true

    // This is how Android's own functions for documents ask
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        @Suppress("DEPRECATION")
        val uri = extras!!.getParcelable<Uri>("uri")!!
        return when (method) {
            "android:createDocument" -> {
                val name = extras.getString(Document.COLUMN_DISPLAY_NAME)!!
                files[name] = File(context!!.filesDir, name).apply { createNewFile() }
                types[name] = extras.getString(Document.COLUMN_MIME_TYPE)!!
                Bundle().apply { putParcelable("uri", DocumentsContract.buildDocumentUriUsingTree(uri, name)) }
            }
            "android:deleteDocument" -> {
                files.remove(DocumentsContract.getDocumentId(uri))
                Bundle()
            }
            else -> error("Unknown: $method")
        }
    }

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?): Cursor =
        MatrixCursor(arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME)).apply { for (name in files.keys) addRow(arrayOf(name, name)) }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
        ParcelFileDescriptor.open(files.getValue(DocumentsContract.getDocumentId(uri)), ParcelFileDescriptor.parseMode(mode))

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?) = 0

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?) = 0

    override fun getType(uri: Uri): String? = null
}
