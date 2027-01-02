package dhp.tpl.groupstickerfix

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/**
 * Minimal pure-Android ContentProvider for sharing the downloaded update APK with PackageInstaller
 * without requiring AndroidX FileProvider.
 */
class ApkFileProvider : ContentProvider() {
    companion object {
        const val AUTHORITY = "dhp.tpl.groupstickerfix.apkprovider"
        const val APK_FILE_NAME = "gsf_update.apk"
        const val DISPLAY_NAME = "GroupStickerFix.apk"
        const val MIME_APK = "application/vnd.android.package-archive"
        val CONTENT_URI: Uri = Uri.parse("content://$AUTHORITY/$APK_FILE_NAME")
    }

    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String? =
        if (uri.lastPathSegment == APK_FILE_NAME) MIME_APK else null

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (uri.lastPathSegment != APK_FILE_NAME) {
            throw FileNotFoundException("Disallowed path: $uri")
        }
        val ctx = context ?: throw FileNotFoundException("No context")
        val file = File(ctx.cacheDir, APK_FILE_NAME)
        if (!file.isFile) {
            throw FileNotFoundException("Update APK not found")
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? {
        if (uri.lastPathSegment != APK_FILE_NAME) return null
        val ctx = context ?: return null
        val file = File(ctx.cacheDir, APK_FILE_NAME)
        if (!file.isFile) return null
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val cursor = MatrixCursor(cols, 1)
        val row = Array<Any?>(cols.size) { i ->
            when (cols[i]) {
                OpenableColumns.DISPLAY_NAME -> DISPLAY_NAME
                OpenableColumns.SIZE -> file.length()
                else -> null
            }
        }
        cursor.addRow(row)
        return cursor
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
