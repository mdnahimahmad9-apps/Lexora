package com.lexora.knowledge.books

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.FileOutputStream

/**
 * Imports a pre-verified knowledge pack (a `.db` file produced offline with
 * exact Unicode + Harakat intact) by copying it into the app's databases
 * directory. The pack must contain the `books`/`chunks`/`chunks_fts` schema.
 * Optional feature; nothing is downloaded (100% offline).
 */
object BookPackImporter {

    fun import(context: Context, uri: Uri, packName: String = "lexora_pack.db"): Boolean {
        return try {
            val dest = File(context.getDatabasePath(packName).parentFile, packName)
            dest.parentFile?.mkdirs()
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(dest).use { out -> input.copyTo(out) }
            } ?: return false
            // Validate schema.
            val db = android.database.sqlite.SQLiteDatabase.openDatabase(dest.absolutePath, null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY)
            val ok = runCatching {
                db.rawQuery("SELECT name FROM sqlite_master WHERE type='table' AND name='chunks'", null).use { c -> c.count > 0 }
            }.getOrDefault(false)
            db.close()
            ok
        } catch (_: Throwable) {
            false
        }
    }
}