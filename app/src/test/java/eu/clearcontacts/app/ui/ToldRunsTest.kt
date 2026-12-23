package eu.clearcontacts.app.ui

import eu.clearcontacts.app.data.BulkResult
import eu.clearcontacts.app.data.ExportProblem
import eu.clearcontacts.app.data.ExportRequest
import eu.clearcontacts.app.data.ExportScope
import eu.clearcontacts.app.data.ExportState
import eu.clearcontacts.app.data.MoveState
import eu.clearcontacts.app.data.finishedRequest
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToldRunsTest {
    private val told = ToldRuns()

    @Test
    fun `each run is told for itself, however alike they are`() {
        val runs = List(2) { MoveState.Finished("Anna", 1, Result.success(BulkResult(1, emptyList()))) }

        told.onTold(runs[0])

        assertEquals(listOf(true, false), runs.map(told::knows))
        told.onTold(runs[1])
        assertEquals(listOf(true, true), runs.map(told::knows))
    }

    @Test
    fun `an export stays the same one after its file was shared`() {
        val request = ExportRequest(ExportScope.All)
        val done = ExportState.Done(request, 1, toShare = File("a"))
        assertNull(ExportState.Running(request).finishedRequest)

        told.onTold(done.finishedRequest!!)
        assertTrue(told.knows(done.copy(toShare = null).finishedRequest!!))
        assertFalse("another one", told.knows(ExportState.Failed(ExportRequest(ExportScope.All), ExportProblem.STOPPED).finishedRequest!!))
    }
}
