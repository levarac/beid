package org.levarac.beid.persistence

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.levarac.beid.sensing.OWNER_KEY_PREFERENCES_NAME
import org.w3c.dom.Element

/**
 * beid#1149: what belongs to one phone is copied neither by a cloud backup
 * nor by a transfer to another phone. The rule files are the ones the manifest
 * names.
 */
class BackupRulesTest {
    @Test
    fun theDeviceSecretTheOwnerKeyAndUnsignedEvidenceAreExcludedFromEveryKindOfCopy() {
        val filesDir = File("files")
        val entries = listOf(
            // Private in the Barnard SDK, which keeps the device secret in it.
            "sharedpref" to "barnard.xml",
            "sharedpref" to "barnard.xml.bak",
            "sharedpref" to "$OWNER_KEY_PREFERENCES_NAME.xml",
            "sharedpref" to "$OWNER_KEY_PREFERENCES_NAME.xml.bak",
            "file" to WindowObservationDraftStore.defaultFile(filesDir).relativeTo(filesDir).path,
            "file" to SessionCheckpointStore.defaultDirectory(filesDir).relativeTo(filesDir).path,
            "file" to WindowSaveStore.defaultDirectory(filesDir).relativeTo(filesDir).path,
            "file" to ClosedUnsignedWindowStore.defaultDirectory(filesDir).relativeTo(filesDir).path,
            // Each phone asks for its own permissions. A file of an earlier build stays on its phone too.
            "file" to "report-sending-allowed-v1",
            "file" to "report-sending-allowed-v2",
            "file" to "earlier-observations-allowed-v1",
        )
        val sets = listOf(
            "fullBackupContent" to "full-backup-content",
            "dataExtractionRules" to "cloud-backup",
            "dataExtractionRules" to "device-transfer",
        )

        val missing = sets.flatMap { (attribute, section) ->
            val excluded = exclusions(attribute, section)
            entries.filterNot { it in excluded }.map { (domain, path) -> "$section: $domain $path" }
        }

        assertEquals(emptyList(), missing)
    }

    private fun exclusions(attribute: String, section: String): List<Pair<String, String>> {
        val application = parse("AndroidManifest.xml").getElementsByTagName("application").item(0) as Element
        val resource = application.getAttribute("android:$attribute")
        assertTrue(resource.startsWith("@xml/"), "android:$attribute must name a rule file")
        val document = parse("res/xml/${resource.removePrefix("@xml/")}.xml")
        val rules = (document.getElementsByTagName(section).item(0) as Element).getElementsByTagName("exclude")
        return (0 until rules.length).map { index ->
            val rule = rules.item(index) as Element
            rule.getAttribute("domain") to rule.getAttribute("path")
        }
    }

    private fun parse(path: String) =
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main", path))
}
