package eu.clearcontacts.app.ui.photo

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException

/** Files the camera app writes photos into. Each is only needed until its photo is read; see res/xml/file_paths.xml. */
class PhotoFiles(private val context: Context) {
    private val folder get() = File(context.cacheDir, "photos")

    /** A new empty file; null if there is no space for one. */
    fun create(): File? = try {
        folder.mkdirs()
        File.createTempFile("photo", ".jpg", folder)
    } catch (_: IOException) {
        null
    }

    /** The address under which another app can write into [file]. */
    fun uri(file: File): Uri = FileProvider.getUriForFile(context, "${context.packageName}.photos", file)

    fun clear() {
        folder.listFiles()?.forEach { it.delete() }
    }
}
