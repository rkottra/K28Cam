package io.github.rkottra.k28cam

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import io.github.rkottra.k28cam.core.CameraException
import io.github.rkottra.k28cam.core.MediaItem
import io.github.rkottra.k28cam.core.Options
import io.github.rkottra.k28cam.core.Problem
import java.io.File

/** Kiolvassa a kamera letöltött fájllistájából a felvételeket, a legújabbal kezdve. */
fun readMedia(cacheDir: File, data: ByteArray, options: Options): List<MediaItem> {
    val file = File.createTempFile("media", ".db", cacheDir)
    try {
        file.writeBytes(data)
        // Üres hibakezelő: a sérült fájlt nem a rendszer törli, hanem hibát jelzünk.
        return SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY) { }.use { db ->
            val tables = db.strings("SELECT name FROM sqlite_master WHERE type='table' ORDER BY name")
            val present = options.mediaTables.filter { it in tables }
            if (present.isEmpty()) {
                throw CameraException(Problem.NO_MEDIA_TABLE, tables.joinToString(", ").ifEmpty { "-" })
            }
            present.flatMap { db.media(it, options) }
        }
    } catch (e: SQLiteException) {
        throw CameraException(Problem.BAD_DATABASE, e.message, cause = e)
    } finally {
        listOf("", "-journal", "-wal", "-shm").forEach { File(file.path + it).delete() }
    }
}

private fun SQLiteDatabase.media(table: String, options: Options): List<MediaItem> {
    val quoted = "\"" + table.replace("\"", "\"\"") + "\""
    val columns = rawQuery("SELECT * FROM $quoted LIMIT 0", null).use { it.columnNames.toList() }
    val index = options.columnIndex(columns)
    if (index < 0) {
        throw CameraException(Problem.BAD_COLUMN, table, options.pathColumn, columns.joinToString(", "))
    }
    val order = if ("id" in columns) " ORDER BY \"id\" DESC" else ""
    // A mód csak segítség: ha az oszlop hiányzik, a felvétel attól még használható.
    val modeIndex = columns.indexOf(options.modeColumn)
    return rawQuery("SELECT * FROM $quoted$order", null).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                val path = cursor.getString(index) ?: continue
                add(MediaItem(path, if (modeIndex < 0 || cursor.isNull(modeIndex)) null else cursor.getInt(modeIndex)))
            }
        }
    }
}

private fun SQLiteDatabase.strings(sql: String): List<String> =
    rawQuery(sql, null).use { cursor ->
        buildList { while (cursor.moveToNext()) cursor.getString(0)?.let(::add) }
    }
