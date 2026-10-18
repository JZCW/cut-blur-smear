package com.upo.cbs

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.core.content.edit
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal object WidgetImageStore {
    private const val PREFS_NAME = "desktop_widget_prefs"
    private const val KEY_LOCKED_IDS = "locked_widget_ids"

    fun imageFile(context: Context, widgetId: Int): File {
        require(widgetId >= 0)
        return File(File(context.filesDir, "desktop_widgets"), "$widgetId.img")
    }

    fun copyImage(context: Context, widgetId: Int, uri: Uri) {
        val resolver = context.contentResolver
        writeAtomically(imageFile(context, widgetId)) { temporaryFile ->
            val input = resolver.openInputStream(uri) ?: throw IOException("Cannot open image")
            input.use { source ->
                FileOutputStream(temporaryFile).use(source::copyTo)
            }
            if (!isDecodableImage(temporaryFile)) throw IOException("Invalid image")
        }
    }

    fun writeBitmap(context: Context, widgetId: Int, bitmap: Bitmap) {
        writeAtomically(imageFile(context, widgetId)) { temporaryFile ->
            FileOutputStream(temporaryFile).use { output ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                    throw IOException("Cannot encode image")
                }
            }
        }
    }

    fun isLocked(context: Context, widgetId: Int): Boolean =
        lockedIds(context).contains(widgetId.toString())

    fun setLocked(context: Context, widgetId: Int, locked: Boolean) {
        val id = widgetId.toString()
        val ids = lockedIds(context)
        if (locked) ids.add(id) else ids.remove(id)
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit {
            putStringSet(KEY_LOCKED_IDS, ids)
        }
    }

    fun delete(context: Context, widgetId: Int) {
        if (widgetId < 0) return
        imageFile(context, widgetId).delete()
        val ids = lockedIds(context)
        ids.remove(widgetId.toString())
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit {
            putStringSet(KEY_LOCKED_IDS, ids)
        }
    }

    private fun lockedIds(context: Context): MutableSet<String> =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getStringSet(KEY_LOCKED_IDS, emptySet())
            .orEmpty()
            .toMutableSet()

    private fun isDecodableImage(file: File): Boolean {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, options)
        return options.outWidth > 0 && options.outHeight > 0
    }

    private fun writeAtomically(destination: File, write: (File) -> Unit) {
        val directory = destination.parentFile ?: throw IOException("Missing image directory")
        if (!directory.exists() && !directory.mkdirs()) throw IOException("Cannot create image directory")
        val temporaryFile = File(directory, ".${destination.name}.${System.nanoTime()}.tmp")
        try {
            write(temporaryFile)
            try {
                Files.move(
                    temporaryFile.toPath(),
                    destination.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporaryFile.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            temporaryFile.delete()
        }
    }
}