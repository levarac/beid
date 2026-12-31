package org.levarac.beid

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.w3c.dom.Element

/**
 * Reads the merged manifests of debug and release, which also hold what the
 * libraries declare. `app/build.gradle.kts` builds both and passes their paths.
 */
class MergedManifestTest {
    @Test
    fun debugManifestHasNothingFromTheMetaMaskSdk() = assertNothingFromTheMetaMaskSdk("debug")

    @Test
    fun releaseManifestHasNothingFromTheMetaMaskSdk() = assertNothingFromTheMetaMaskSdk("release")

    private fun assertNothingFromTheMetaMaskSdk(buildType: String) {
        val path = assertNotNull(System.getProperty("beid.mergedManifest.$buildType"), "No $buildType manifest was passed")
        val manifest = File(path)
        assertTrue(manifest.isFile, "Missing $buildType manifest: $path")

        val names = namesIn(manifest)

        assertTrue("activity org.levarac.beid.MainActivity" in names, "Not beid's manifest: $names")
        assertEquals(emptyList(), names.filter { it.substringAfter(' ').startsWith("io.metamask") })
    }

    /** Every `android:name` with its element, such as "activity org.levarac.beid.MainActivity". */
    private fun namesIn(manifest: File): List<String> {
        val document = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(manifest)
        val elements = document.getElementsByTagName("*")
        return (0 until elements.length).map { elements.item(it) as Element }
            .filter { it.hasAttributeNS(ANDROID, "name") }
            .map { "${it.tagName} ${it.getAttributeNS(ANDROID, "name")}" }
    }

    private companion object {
        const val ANDROID = "http://schemas.android.com/apk/res/android"
    }
}
