package eu.clearcontacts.app.data

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Nobody tells when the other app has read a file, and some send it only once there is a connection. */
private const val KEPT_MS = 24 * 60 * 60 * 1_000L

/** By how much a file may be dated in the future, because clocks are corrected by a few seconds all the time. */
private const val AHEAD_MS = 60_000L

/** Files in [folder] on their way to another app; see res/xml/file_paths.xml. */
class ShareFiles(private val folder: File, private val now: () -> Long = System::currentTimeMillis) {
    /**
     * A file called [name] with what [write] writes. One of the same name is replaced only when the new one is
     * complete, and whoever is reading the old one can go on. What [write] throws reaches the caller.
     */
    suspend fun create(name: String, write: suspend (OutputStream) -> Unit): File = withContext(Dispatchers.IO) {
        folder.mkdirs()
        removeOld()
        val unfinished = File.createTempFile("share", ".tmp", folder)
        try {
            unfinished.outputStream().buffered().use { write(it) }
            val file = File(folder, name)
            Files.move(unfinished.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE)
            file
        } finally {
            unfinished.delete()
        }
    }

    /** Deletes the files that no other app should need any more, and those from the future: after a clock was set back they would stay for long. */
    fun removeOld() {
        folder.listFiles()?.filter { now() - it.lastModified() !in -AHEAD_MS..KEPT_MS }?.forEach { it.delete() }
    }
}

/** The address under which another app can read [file], which [ShareFiles] made. */
fun shareUri(context: Context, file: File): Uri = FileProvider.getUriForFile(context, context.fileAuthority, file)

/** Whether [uri] leads to our own files; an address can also name a user of the phone, as in 10@authority. */
fun Context.isOwnFile(uri: Uri): Boolean = uri.authority.orEmpty().substringAfterLast('@') == fileAuthority

private val Context.fileAuthority get() = "$packageName.photos"
