package org.levarac.beid.sensing

import java.io.File
import java.io.InputStream
import java.util.jar.JarFile
import kotlin.test.Test
import kotlin.test.assertTrue
import org.levarac.beid.methodReferences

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
            if (!path.endsWith(".class") || path == "$owner.class") return
            seen += path
            for ((receiver, name) in methodReferences(open())) {
                if (receiver == owner && name in changes) callers += "$path calls ReportSending.$name"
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
        assertTrue(callers.isEmpty(), callers.joinToString("\n"))
    }
}
