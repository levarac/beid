package org.levarac.beid.sensing

import java.io.File
import java.io.InputStream
import java.util.jar.JarFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.levarac.beid.BuildConfig
import org.levarac.beid.methodReferencesWithDescriptors

class ReportSendingWiringTest {
    private val privateAnswer = "(ZLkotlin/jvm/functions/Function1;)V"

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
                if (path == "$owner.class" && name == "answer" && descriptor == privateAnswer) {
                    continue
                }
                callers += "$path calls ReportSending.$name$descriptor"
            }
        }

        // The runtime jar combines Kotlin and Java. With separate class directories
        // the generated BuildConfig identifies the output of javac.
        fun outputOf(clazz: Class<*>) = File(clazz.protectionDomain.codeSource.location.toURI())
        val outputs = setOf(outputOf(type), outputOf(BuildConfig::class.java))
        for (output in outputs) {
            if (output.isDirectory) {
                output.walkTopDown().filter { it.isFile }.forEach { file ->
                    inspect(file.relativeTo(output).invariantSeparatorsPath) { file.inputStream() }
                }
            } else {
                JarFile(output).use { jar ->
                    for (entry in jar.entries()) inspect(entry.name) { jar.getInputStream(entry) }
                }
            }
        }
        assertTrue("org/levarac/beid/MainActivity.class" in seen, "Missing app classes in $outputs")
        assertTrue("org/levarac/beid/BuildConfig.class" in seen, "Missing Java classes in $outputs")
        assertTrue("$owner.class" in seen, "Missing ReportSending in $outputs")
        assertTrue(callers.isEmpty(), callers.joinToString("\n"))
        checkPrivateDelegation(outputOf(type), type.name)
    }

    // The constant pool records the private overload once, however many places call it.
    // Use the test JDK to check the two individual calls inside this class.
    private fun checkPrivateDelegation(output: File, className: String) {
        val javap = File(System.getProperty("java.home"), "bin/javap")
        val process = ProcessBuilder(javap.path, "-classpath", output.path, "-p", "-c", className)
            .redirectErrorStream(true).start()
        val lines = process.inputStream.bufferedReader().use { it.readLines() }
        assertEquals(0, process.waitFor(), "Cannot inspect $className")
        var method = ""
        val delegations = mutableListOf<String>()
        for (line in lines) {
            if (line.startsWith("  ") && !line.startsWith("   ")) method = line.trim()
            if (line.trimEnd().endsWith("Method answer:$privateAnswer")) delegations += method
        }
        assertEquals(
            listOf("public final void answer(boolean);", "public final void answerAtJoin(boolean);"),
            delegations.sorted(),
        )
    }
}
