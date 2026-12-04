package dev.astradrop.quickshare

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import dev.astradrop.History
import dev.astradrop.ReceivedItem
import dev.astradrop.SaveFolderPref
import dev.astradrop.ShareState
import java.io.BufferedOutputStream
import java.io.OutputStream

/**
 * MediaStore sink factory and History recorder for files and texts received via Quick Share.
 */
class QsMediaSaver(
    context: Context,
    private val peerName: String,
) : QsInboundSession.SinkFactory {
    private val app = context.applicationContext

    override fun openFile(meta: QsFrames.QsFileMeta): QsInboundSession.FileSink {
        val safeName = sanitizeFilename(meta.name)
        val mime = ShareState.resolveMime(meta.mime, safeName)
        val cleanParent = sanitizeFolder(meta.parentFolder)
        val baseDir = SaveFolderPref.folder(app)

        // same routing as HttpServer.insertMedia: photos/videos stay in Gallery even inside a folder
        val relDir = if (cleanParent.isNotEmpty()) "$baseDir/$cleanParent" else baseDir
        val (collection, relPath) = when {
            mime.startsWith("image/") -> {
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to "Pictures/$relDir"
            }
            mime.startsWith("video/") -> {
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to "Movies/$relDir"
            }
            else -> {
                MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to "Download/$relDir"
            }
        }

        val uri = insertPending(collection, relPath, safeName, mime)
            ?: throw IllegalStateException("Could not create MediaStore entry for $safeName")
        val rawStream = app.contentResolver.openOutputStream(uri)
            ?: run {
                runCatching { app.contentResolver.delete(uri, null, null) }
                throw IllegalStateException("Could not open MediaStore stream for $safeName")
            }
        return MediaSink(uri, safeName, mime, BufferedOutputStream(rawStream, 65_536))
    }

    fun recordTexts(texts: List<Pair<QsFrames.QsTextMeta, String>>) {
        var added = false
        for ((_, text) in texts) {
            if (text.isNotEmpty()) {
                History.addText(app, text, peerName)
                added = true
            }
        }
        if (added) ShareState.notifyChanged()
    }

    private fun insertPending(collection: Uri, relPath: String, name: String, mime: String): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val cr = app.contentResolver
        return cr.insert(collection, values) ?: run {
            val dot = name.lastIndexOf('.')
            val suffix = (System.nanoTime() % 10_000).toInt()
            val unique = if (dot > 0) {
                "${name.substring(0, dot)} ($suffix)${name.substring(dot)}"
            } else {
                "$name ($suffix)"
            }
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, unique)
            cr.insert(collection, values)
        }
    }

    private inner class MediaSink(
        private val uri: Uri,
        private val name: String,
        private val mime: String,
        private val out: OutputStream,
    ) : QsInboundSession.FileSink {
        private var closed = false

        override fun write(bytes: ByteArray, offset: Int, len: Int) {
            out.write(bytes, offset, len)
        }

        override fun finish() {
            if (closed) return
            closed = true
            out.flush()
            out.close()
            val clearPending = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            app.contentResolver.update(uri, clearPending, null, null)
            val item = ReceivedItem(name, uri, mime)
            ShareState.received.add(0, item)
            History.addFile(app, item, peerName)
            ShareState.notifyChanged()
        }

        override fun abort() {
            if (closed) return
            closed = true
            runCatching { out.close() }
            runCatching { app.contentResolver.delete(uri, null, null) }
        }
    }

    companion object {
        fun sanitizeFilename(raw: String): String {
            val leaf = raw.replace('\\', '/').substringAfterLast('/')
            val cleaned = leaf.replace(Regex("[\\\\/:*?\"<>|\\x00-\\x1f]"), "_").trim()
            return if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") "file" else cleaned.take(180)
        }

        fun sanitizeFolder(raw: String): String {
            if (raw.isBlank()) return ""
            return raw.replace('\\', '/')
                .split('/')
                .map { it.replace(Regex("[\\\\/:*?\"<>|\\x00-\\x1f]"), "_").trim() }
                .filter { it.isNotEmpty() && it != "." && it != ".." }
                .take(8)
                .joinToString("/")
                .take(180)
                .trimEnd('/')
        }
    }
}
