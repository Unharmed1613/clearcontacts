package eu.clearcontacts.app

import android.accounts.AccountManager
import android.content.ContentResolver
import android.os.Build
import android.provider.ContactsContract.RawContacts.DefaultAccount
import android.provider.ContactsContract.RawContacts.DefaultAccount.DefaultAccountAndState
import androidx.annotation.RequiresApi
import androidx.test.platform.app.InstrumentationRegistry
import java.lang.reflect.Method
import org.junit.Assume.assumeNoException
import org.junit.Assume.assumeTrue
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

private const val PERMISSION = "android.permission.SET_DEFAULT_ACCOUNT_FOR_CONTACTS"

/**
 * Lets a test switch Android's default account for new contacts and puts back what was set before.
 * Only the setting changes; nothing is written to the account. Tests skip themselves before API 36,
 * without a Google account and without `am instrument --no-hidden-api-checks`.
 */
class DefaultAccountRule : TestRule {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val resolver get() = instrumentation.targetContext.contentResolver
    private var restore: () -> Unit = {}

    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            try {
                base.evaluate()
            } finally {
                restore()
            }
        }
    }

    /** Makes a cloud account the default until the test ends. */
    fun setCloud() {
        assumeTrue("Needs API 36", Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA)
        switchToGoogle()
    }

    @RequiresApi(Build.VERSION_CODES.BAKLAVA)
    private fun switchToGoogle() {
        val setter = setter()
        val google = AccountManager.get(instrumentation.targetContext).getAccountsByType("com.google").firstOrNull()
        assumeTrue("Needs a Google account", google != null)
        val before = DefaultAccount.getDefaultAccountForNewContacts(resolver)
        restore = {
            set(setter, before)
            // Without the values: they name an account.
            check(DefaultAccount.getDefaultAccountForNewContacts(resolver) == before) { "Default account not restored" }
        }
        set(setter, DefaultAccountAndState.ofCloud(google!!))
        check(DefaultAccount.getDefaultAccountForNewContacts(resolver).state == DefaultAccountAndState.DEFAULT_ACCOUNT_STATE_CLOUD)
    }

    @RequiresApi(Build.VERSION_CODES.BAKLAVA)
    private fun setter(): Method = try {
        DefaultAccount::class.java.getMethod(
            "setDefaultAccountForNewContacts",
            ContentResolver::class.java,
            DefaultAccountAndState::class.java,
        )
    } catch (e: NoSuchMethodException) {
        assumeNoException("Needs --no-hidden-api-checks", e)
        throw e
    }

    @RequiresApi(Build.VERSION_CODES.BAKLAVA)
    private fun set(setter: Method, state: DefaultAccountAndState) {
        instrumentation.uiAutomation.adoptShellPermissionIdentity(PERMISSION)
        try {
            setter.invoke(null, resolver, state)
        } finally {
            instrumentation.uiAutomation.dropShellPermissionIdentity()
        }
    }
}
