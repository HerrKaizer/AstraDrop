package dev.astradrop

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/**
 * Read-only, non-exported provider for the app's own compressed / converted copies
 * (cacheDir/converted), so a viewer app can open them with a one-off read grant.
 * Uri: content://<applicationId>.files/c/<file name>
 */
class CacheFiles : ContentProvider() {
    override fun onCreate() = true

    private fun fileFor(uri: Uri): File {
        val ctx = context ?: throw FileNotFoundException()
        val segs = uri.pathSegments
        if (segs.size != 2 || segs[0] != "c") throw FileNotFoundException(uri.toString())
        val dir = File(ctx.cacheDir, "converted").canonicalFile
        val f = File(dir, segs[1]).canonicalFile
        if (f.parentFile != dir || !f.isFile) throw FileNotFoundException(uri.toString())
        return f
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("read-only")
        return ParcelFileDescriptor.open(fileFor(uri), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String? = runCatching {
        ShareState.resolveMime("", fileFor(uri).name)
    }.getOrNull()

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
        val f = runCatching { fileFor(uri) }.getOrNull() ?: return null
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(cols, 1).apply {
            addRow(cols.map { when (it) { OpenableColumns.DISPLAY_NAME -> f.name; OpenableColumns.SIZE -> f.length(); else -> null } })
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

    companion object {
        /** A content:// Uri another app can open for a file:// copy in cacheDir/converted; others pass through. */
        fun shareable(ctx: Context, uri: Uri): Uri {
            if (uri.scheme != "file") return uri
            val name = File(uri.path ?: return uri).name
            return Uri.Builder().scheme("content").authority("${ctx.packageName}.files").appendPath("c").appendPath(name).build()
        }
    }
}
