package eu.clearcontacts.app

import android.Manifest
import android.content.pm.PackageManager
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import org.junit.rules.RuleChain
import org.junit.rules.TestRule

/**
 * Access to the contacts for a test. Granting it takes Android's only UI automation, which fails while other tests on the same
 * phone have that, so it is left out if the access is already there.
 */
fun contactsAccess(): TestRule {
    val permissions = arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val hasAll = permissions.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    return if (hasAll) RuleChain.emptyRuleChain() else GrantPermissionRule.grant(*permissions)
}
