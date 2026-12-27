package io.github.rkottra.k28cam

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.net.Uri
import android.provider.MediaStore
import io.github.rkottra.k28cam.core.CameraException
import io.github.rkottra.k28cam.core.CameraHttp
import io.github.rkottra.k28cam.core.MediaItem
import io.github.rkottra.k28cam.core.Problem
import java.io.IOException

/** A telefon galériájába ment. Félbeszakadt letöltésből nem marad fájl. */
class Gallery(private val resolver: ContentResolver) {

    private class Target(val collection: Uri, val mime: String, val folder: String)

    private fun targetOf(item: MediaItem): Target {
        val volume = MediaStore.VOLUME_EXTERNAL_PRIMARY
        val images = MediaStore.Images.Media.getContentUri(volume)
        val videos = MediaStore.Video.Media.getContentUri(volume)
        return when (item.extension) {
            "jpg", "jpeg" -> Target(images, "image/jpeg", MEDIA_FOLDER)
            "png" -> Target(images, "image/png", MEDIA_FOLDER)
            "dng" -> Target(images, "image/x-adobe-dng", MEDIA_FOLDER)
            "mp4" -> Target(videos, "video/mp4", MEDIA_FOLDER)
            "mov" -> Target(videos, "video/quicktime", MEDIA_FOLDER)
            else -> Target(
                MediaStore.Downloads.getContentUri(volume), "application/octet-stream", OTHER_FOLDER,
            )
        }
    }

    /** A már letöltött, azonos nevű és méretű fájl. */
    fun find(item: MediaItem, size: Long): Uri? {
        if (size < 0) return null
        val target = targetOf(item)
        val columns = MediaStore.MediaColumns.DISPLAY_NAME + "=? AND " +
            MediaStore.MediaColumns.RELATIVE_PATH + "=? AND " + MediaStore.MediaColumns.SIZE + "=?"
        return resolver.query(
            target.collection, arrayOf(MediaStore.MediaColumns._ID), columns,
            arrayOf(item.name, target.folder, size.toString()), null,
        )?.use { if (it.moveToFirst()) ContentUris.withAppendedId(target.collection, it.getLong(0)) else null }
    }

    fun create(item: MediaItem, onSaved: (Uri) -> Unit): CameraHttp.Sink {
        val target = targetOf(item)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, item.name)
            put(MediaStore.MediaColumns.MIME_TYPE, target.mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, target.folder)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = saving { resolver.insert(target.collection, values) ?: throw IOException("MediaStore insert") }
        val stream = try {
            saving { resolver.openOutputStream(uri) ?: throw IOException("MediaStore open") }
        } catch (e: CameraException) {
            resolver.delete(uri, null, null)
            throw e
        }
        return object : CameraHttp.Sink {
            private var done = false

            override fun write(buffer: ByteArray, count: Int) = saving { stream.write(buffer, 0, count) }

            override fun commit() {
                saving {
                    stream.close()
                    resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                }
                done = true
                onSaved(uri)
            }

            override fun close() {
                if (done) return
                runCatching { stream.close() }
                runCatching { resolver.delete(uri, null, null) }
            }
        }
    }

    private fun <T> saving(action: () -> T): T = try {
        action()
    } catch (e: Exception) {
        val text = generateSequence<Throwable>(e) { it.cause }.joinToString(" / ") { it.message ?: it.javaClass.simpleName }
        throw CameraException(if ("ENOSPC" in text) Problem.NO_SPACE else Problem.SAVE_FAILED, text, cause = e)
    }

    companion object {
        const val MEDIA_FOLDER = "DCIM/K28Cam/"
        const val OTHER_FOLDER = "Download/K28Cam/"
    }
}
