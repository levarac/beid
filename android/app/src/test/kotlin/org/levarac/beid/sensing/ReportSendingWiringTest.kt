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

    /** Both public answer methods of ReportSending end in its private overload. */
    @Test
    fun onlyThePermissionScreensAnswerForThePerson() {
        val changes = setOf("answer", "answerAtJoin", "allowEarlierObservations", "withdraw")
        assertEquals(
            listOf(
                "navigation/AppNavHostKt calls ReportSending.answer(Z)V",
                "sensing/ReportSending calls ReportSending.answer$privateAnswer",
                "ui/screens/AccountObservationSendingKt calls ReportSending.allowEarlierObservations()V",
                "ui/screens/AccountObservationSendingKt calls ReportSending.answer(Z)V",
                "ui/screens/AccountObservationSendingKt calls ReportSending.withdraw()Z",
                "ui/screens/EventJoinViewModel calls ReportSending.answerAtJoin(Z)V",
            ),
            callersOf(setOf(ReportSending::class.java), changes),
        )
        checkPrivateDelegation(outputOf(ReportSending::class.java), ReportSending::class.java.name)
    }

    /** beid#951: any other way into a join would pass by the question. The lab join has none, on purpose. */
    @Test
    fun onlyTheViewModelThatAsksStartsAJoin() {
        assertEquals(
            listOf(
                "MainActivity calls EventJoinCoordinator.joinNearbyEvent(Ljava/lang/String;)V",
                "ui/screens/EventJoinViewModel calls EventJoinSession.joinEvent(Ljava/lang/String;)V",
                "ui/screens/EventJoinViewModel calls EventJoinSession.joinNearbyEvent(Ljava/lang/String;)V",
            ),
            callersOf(
                setOf(EventJoinSession::class.java, EventJoinCoordinator::class.java),
                setOf("joinEvent", "joinNearbyEvent"),
            ),
        )
    }

    /** Every caller in the app. Lambdas and callable references count for the class that contains them. */
    private fun callersOf(types: Set<Class<*>>, methods: Set<String>): List<String> {
        val owners = types.associate { it.name.replace('.', '/') to it.simpleName }
        val callers = sortedSetOf<String>()
        val seen = mutableSetOf<String>()

        fun inspect(path: String, open: () -> InputStream) {
            if (!path.endsWith(".class")) return
            seen += path
            for ((receiver, name, descriptor) in methodReferencesWithDescriptors(open())) {
                val type = owners[receiver] ?: continue
                if (name !in methods) continue
                val caller = path.removeSuffix(".class").substringBefore('$').removePrefix("org/levarac/beid/")
                callers += "$caller calls $type.$name$descriptor"
            }
        }

        // The runtime jar combines Kotlin and Java. With separate class directories
        // the generated BuildConfig identifies the output of javac.
        val outputs = setOf(outputOf(ReportSending::class.java), outputOf(BuildConfig::class.java))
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
        assertTrue(owners.keys.all { "$it.class" in seen }, "Missing $types in $outputs")
        return callers.toList()
    }

    private fun outputOf(type: Class<*>) = File(type.protectionDomain.codeSource.location.toURI())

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
