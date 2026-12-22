package eu.clearcontacts.app.data

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element

/** Safety copies hold contact data. As soon as there is one include, Android backs up nothing else. */
class BackupRulesTest {
    private fun root(path: String): Element = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main", path)).documentElement

    private fun Element.elements(name: String): List<Element> = getElementsByTagName(name).let { list -> List(list.length) { list.item(it) as Element } }

    private fun assertOnlySettings(rules: Element) =
        assertEquals(listOf("file" to "datastore/"), rules.elements("include").map { it.getAttribute("domain") to it.getAttribute("path") })

    @Test
    fun `only the settings leave the phone, by backup or by transfer`() {
        assertOnlySettings(root("res/xml/backup_rules.xml"))
        val rules = root("res/xml/data_extraction_rules.xml")
        // A missing section would allow everything.
        assertOnlySettings(rules.elements("cloud-backup").single())
        assertOnlySettings(rules.elements("device-transfer").single())
    }

    @Test
    fun `the rules are in use`() {
        val application = root("AndroidManifest.xml").elements("application").single()
        assertEquals("@xml/backup_rules", application.getAttribute("android:fullBackupContent"))
        assertEquals("@xml/data_extraction_rules", application.getAttribute("android:dataExtractionRules"))
    }
}
