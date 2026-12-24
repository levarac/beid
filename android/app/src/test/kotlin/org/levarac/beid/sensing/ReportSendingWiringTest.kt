package org.levarac.beid.sensing

import java.io.File
import java.io.InputStream
import java.util.jar.JarFile
import kotlin.test.Test
import kotlin.test.assertTrue
import org.levarac.beid.methodReferencesWithDescriptors

class ReportSendingWiringTest {
    @Test
    fun productionCodeLeavesSendingUnansweredUntilThereIsAPermissionScreen() {
        val type = ReportSending::class.java
        val owner = type.name.replace('.', '/')
        val changes = setOf("answer", "answerAtJoin", "withdraw")
        val callers = mutableListOf<String>()
        val seen = mutableSetOf<String>()

        // Include generated classes for bound and unbound Kotlin callable references.
        fun inspect(path: String, open: () -> InputStream) {
            if (!path.endsWith(".class")) return
            seen += path
            for ((receiver, name, descriptor) in methodReferencesWithDescriptors(open())) {
                if (receiver != owner || name !in changes) continue
                // Both public answer methods delegate to this private overload.
                if (path == "$owner.class" && name == "answer" && descriptor == "(ZLkotlin/jvm/functions/Function1;)V") {
                    continue
                }
                callers += "$path calls ReportSending.$name$descriptor"
            }
        }

        val output = File(type.protectionDomain.codeSource.location.toURI())
        if (output.isDirectory) {
            output.walkTopDown().filter { it.isFile }.forEach { file ->
                inspect(file.relativeTo(output).invariantSeparatorsPath) { file.inputStream() }
            }
        } else {
            JarFile(output).use { jar ->
                for (entry in jar.entries()) inspect(entry.name) { jar.getInputStream(entry) }
            }
        }
        assertTrue("org/levarac/beid/MainActivity.class" in seen, "Missing app classes in $output")
        assertTrue("$owner.class" in seen, "Missing ReportSending in $output")
        assertTrue(callers.isEmpty(), callers.joinToString("\n"))
    }
}
