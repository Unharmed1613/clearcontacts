package eu.clearcontacts.app.data

import eu.clearcontacts.app.core.AccountRef
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Where an import stands. Those that are no data class are compared by reference: each file is its own. */
sealed interface ImportState {
    data object Idle : ImportState

    /** A file is being copied and counted. */
    class Opening(internal val job: Job) : ImportState

    /** Nothing in the file can be imported. [broken] is null if it could not be read at all, [isTooLarge] if the phone has no room for it. */
    class Unusable(val broken: Int?, val isTooLarge: Boolean = false) : ImportState

    /** Waits for the user to agree. */
    class Preview(internal val file: ImportFile, val count: ImportCount) : ImportState

    /** [tried] is null while the Safety copy is being made. */
    data class Running(val count: ImportCount, val tried: Int? = null, val stopping: Boolean = false) : ImportState

    /** Stays until the user has seen it. A failure has the meaning that it has for [BulkActions.import]. */
    class Finished(val count: ImportCount, val result: Result<BulkResult>) : ImportState
}

/**
 * The one import there can be at a time, from the file to the result. It outlives the screens in [scope]; [folder] is
 * its own and holds the copy of the file. [mark] is an empty file that is there while Contacts are being written, so that
 * the next start knows of an import that was cut off.
 */
class Imports(
    private val scope: CoroutineScope,
    private val folder: File,
    private val bulk: BulkActions,
    private val mark: File,
    private val freeSpace: (File) -> Long = File::getUsableSpace,
    private val onProblem: (String, Exception) -> Unit = ::logProblem,
) {
    private val mutableState = MutableStateFlow<ImportState>(ImportState.Idle)
    val state: StateFlow<ImportState> = mutableState.asStateFlow()

    private val stop = MutableStateFlow(false)

    private val mutableWasCutOff = MutableStateFlow(mark.exists())

    /** The process was killed in the middle of the last import, until that [onCutOffTold]. */
    val wasCutOff: StateFlow<Boolean> = mutableWasCutOff.asStateFlow()

    init {
        // Left over if the process was killed.
        folder.listFiles()?.forEach { it.delete() }
    }

    /**
     * Copies the file that [source] gives and counts what is in it. It takes the place of one that has not been imported
     * yet; false if an import is running or its result has not been [close]d.
     */
    fun open(source: () -> InputStream?): Boolean {
        lateinit var opening: ImportState.Opening
        opening = ImportState.Opening(
            scope.launch(Dispatchers.IO, CoroutineStart.LAZY) {
                val file = ImportFile(File(folder, "${UUID.randomUUID()}.vcf"), freeSpace)
                var isKept = false
                try {
                    val next = read(source, file)
                    if (next !is ImportState.Preview) file.delete()
                    isKept = mutableState.compareAndSet(opening, next)
                } finally {
                    if (!isKept) file.delete()
                }
            },
        )
        val before = mutableState.getAndUpdate { if (it.isReplaceable) opening else it }
        if (!before.isReplaceable) {
            opening.job.cancel()
            return false
        }
        discard(before)
        opening.job.start()
        return true
    }

    private suspend fun read(source: () -> InputStream?, file: ImportFile): ImportState = try {
        source().use { input ->
            if (input == null) throw FileNotFoundException()
            file.fill(input)
        }
        val count = file.count()
        if (count.contacts > 0) ImportState.Preview(file, count) else ImportState.Unusable(count.broken)
    } catch (e: CancellationException) {
        throw e
    } catch (_: NoSpaceException) {
        ImportState.Unusable(broken = null, isTooLarge = true)
    } catch (e: Exception) {
        // The file comes from another app, which can fail in any way.
        onProblem("Reading a file to import failed", e)
        ImportState.Unusable(null)
    }

    /** Imports the file of [preview] into [target]. False if that is not what is waiting any more, such as after a second tap. */
    fun start(preview: ImportState.Preview, target: AccountRef): Boolean {
        if (!mutableState.compareAndSet(preview, ImportState.Running(preview.count))) return false
        stop.value = false
        scope.launch {
            val result = try {
                bulk.import(preview.file.cards(), target, stop) { tried ->
                    // The Safety copy is there now, and the first Contact comes next.
                    if (tried == 0) setMark()
                    updateRunning { it.copy(tried = tried) }
                }
            } finally {
                mark.delete()
                preview.file.delete()
            }
            mutableState.value = ImportState.Finished(preview.count, result)
        }
        return true
    }

    /** An import must not fail for the lack of it. */
    private fun setMark() = try {
        mark.createNewFile()
    } catch (e: IOException) {
        onProblem("Noting that an import has begun failed", e)
    }

    /** The user knows of the import that was cut off. */
    fun onCutOffTold() {
        // One that has begun meanwhile sets its own.
        if (mutableWasCutOff.compareAndSet(expect = true, update = false) && mutableState.value !is ImportState.Running) mark.delete()
    }

    /** Ends a running import before the next Contact. */
    fun stop() {
        updateRunning { it.copy(stopping = true) }
        if (mutableState.value is ImportState.Running) stop.value = true
    }

    private fun updateRunning(change: (ImportState.Running) -> ImportState.Running) = mutableState.update { if (it is ImportState.Running) change(it) else it }

    /** The user is done with [seen]: drops a file that is not to be imported, or a result. A running import goes on. */
    fun close(seen: ImportState) {
        if (seen !is ImportState.Running && mutableState.compareAndSet(seen, ImportState.Idle)) discard(seen)
    }

    private fun discard(state: ImportState) = when (state) {
        is ImportState.Opening -> state.job.cancel()
        is ImportState.Preview -> state.file.delete()
        else -> Unit
    }
}

private val ImportState.isReplaceable get() = this !is ImportState.Running && this !is ImportState.Finished
