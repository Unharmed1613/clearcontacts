package eu.clearcontacts.app.ui.transfer

import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.data.AccountInfo
import eu.clearcontacts.app.data.AccountKind
import eu.clearcontacts.app.data.ImportState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class ImportChoiceTest {
    private val device = AccountRef(null, null)
    private val cloud = AccountRef("me", "com.example")
    private val deviceInfo = AccountInfo(device, AccountKind.DEVICE, "Device", writable = true, acceptsNew = true)
    private val cloudInfo = AccountInfo(cloud, AccountKind.SYNCED, "me", writable = true, acceptsNew = true)

    private var hasAccess = true

    // Without access Android does not tell of the others.
    private val choice = ImportChoice({ hasAccess }) { if (hasAccess) listOf(deviceInfo, cloudInfo) to cloud else listOf(deviceInfo) to null }

    private suspend fun step(file: ImportState) = choice.step(flowOf(file), flowOf(null), flowOf(emptySet())).first()
    private suspend fun account(file: ImportState) = (step(file) as ImportStep.Ready).target.account

    @Test
    fun `no account is offered without access, and all of them after it was given`() = runTest {
        val file = ImportState.Unusable(null)
        assertEquals(ImportStep.Loading, step(file))
        hasAccess = false
        choice.refresh()
        assertEquals(ImportStep.NeedsAccess, step(file))

        hasAccess = true
        choice.refresh()

        val target = (step(file) as ImportStep.Ready).target
        assertEquals(listOf(deviceInfo, cloudInfo), target.accounts)
        assertEquals(cloud, target.account)
    }

    @Test
    fun `access that is withdrawn takes the choice away again`() = runTest {
        val file = ImportState.Unusable(null)
        choice.refresh()
        assertEquals(cloud, account(file))

        hasAccess = false
        choice.refresh()

        assertEquals(ImportStep.NeedsAccess, step(file))
    }

    @Test
    fun `an account is picked for one file only`() = runTest {
        val first = ImportState.Unusable(null)
        choice.refresh()
        choice.pick(first, device)

        assertEquals(device, account(first))
        assertEquals(cloud, account(ImportState.Unusable(null)))
    }
}
