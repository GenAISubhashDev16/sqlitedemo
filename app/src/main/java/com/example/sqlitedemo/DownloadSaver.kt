package com.example.sqlitedemo


import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream

/**
 * Saves a file where the user can find it.
 *
 *  - Android 10 and newer: the public Downloads folder (MediaStore). No permission needed.
 *  - Android 9 and older: the app's own Download folder on external storage
 *    (Android/data/<package>/files/Download). No permission needed either.
 *
 * Returns a short text with the location, to show on screen.
 */
object DownloadSaver {

    fun save(
        context: Context,
        fileName: String,
        mimeType: String,
        write: (OutputStream) -> Unit
    ): String {

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {

            val resolver = context.contentResolver

            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }

            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("Cannot create the file in Downloads")

            try {
                val stream = resolver.openOutputStream(uri)
                    ?: throw IOException("Cannot open the file for writing")
                stream.use { write(it) }

                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            } catch (e: Exception) {
                resolver.delete(uri, null, null)     // do not leave a broken file behind
                throw e
            }

            return "Downloads/$fileName"
        }

        val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
        dir.mkdirs()

        val file = File(dir, fileName)
        FileOutputStream(file).use { write(it) }

        return file.absolutePath
    }
}
