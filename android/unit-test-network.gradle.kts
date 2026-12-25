import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentSkipListSet
import kotlin.concurrent.thread

// Applied by :app and :shared. A JVM unit test must not ask another machine.
// Every request that is not to this machine goes to a proxy that refuses it, and
// then the test task fails and names the host. The app hides such a failure, so
// a test that forgets to replace a client would otherwise pass.

/** The proxy. It passes nothing on: it reads one request, notes its host and refuses. */
class OutsideRequestTrap(private val report: (String) -> Unit) : TestListener {
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val running = ConcurrentHashMap.newKeySet<String>()
    private val seen = ConcurrentSkipListSet<String>()

    val port: Int get() = server.localPort
    val requests: Set<String> get() = seen

    init {
        thread(isDaemon = true, name = "outside-request-trap") {
            while (true) {
                val client = try { server.accept() } catch (_: SocketException) { break }
                runCatching {
                    client.use {
                        it.soTimeout = 5_000
                        // Read all headers: closing earlier could reset the refusal.
                        val head = it.getInputStream().bufferedReader().lineSequence().takeWhile(String::isNotEmpty).toList()
                        val host = hostOf(head.firstOrNull().orEmpty())
                        // The route to this machine is direct. Only UnitTestNetworkTest asks here for it, to read the answer.
                        if (host.substringBefore(":") != "127.0.0.1") note(host)
                        val body = "Unit tests must not ask $host\n"
                        it.getOutputStream().write(
                            ("HTTP/1.1 403 Refused in unit tests\r\nContent-Length: ${body.toByteArray().size}\r\n" +
                                "Connection: close\r\n\r\n$body").toByteArray(),
                        )
                    }
                }
            }
        }
    }

    // "CONNECT host:443 HTTP/1.1" for HTTPS, "GET http://host/path?query HTTP/1.1" for HTTP.
    // Only the host and port are kept: a path or a query can hold an event code.
    private fun hostOf(requestLine: String): String =
        requestLine.split(" ").getOrElse(1) { "an unreadable address" }
            .substringAfter("://").substringBefore("/").substringBefore("?").substringBefore("#").substringAfterLast("@")

    // Gradle hears of a test a little late. The name can be that of the test before
    // the one that asked, and a very short test can be missed.
    private fun note(host: String) {
        val tests = running.sorted().joinToString().ifEmpty { "a very short test" }
        val request = "$host, during $tests"
        if (seen.add(request)) report(request)
    }

    override fun beforeSuite(suite: TestDescriptor) = Unit
    override fun beforeTest(test: TestDescriptor) { running += "${test.className}.${test.name}" }
    override fun afterTest(test: TestDescriptor, result: TestResult) { running -= "${test.className}.${test.name}" }
    override fun afterSuite(suite: TestDescriptor, result: TestResult) { if (suite.parent == null) server.close() }
}

// Set only by someone who runs the test in :shared that reads the real Sepolia registry.
val readsRealRegistry = project.path == ":shared" && providers.environmentVariable("BEID_RUN_SEPOLIA_REGISTRY_TEST").orNull == "1"

if (!readsRealRegistry) {
    tasks.withType<Test>().configureEach {
        lateinit var trap: OutsideRequestTrap
        doFirst {
            trap = OutsideRequestTrap { logger.error("Unit test request to another machine: $it") }
            addTestListener(trap)
            listOf("http", "https").forEach { scheme ->
                systemProperty("$scheme.proxyHost", "127.0.0.1")
                systemProperty("$scheme.proxyPort", trap.port)
            }
            systemProperty("http.nonProxyHosts", "localhost|127.*|[::1]")
        }
        doLast {
            if (trap.requests.isNotEmpty()) {
                throw GradleException(
                    "Unit tests asked another machine. Give the code under test a fake client, " +
                        "or a stub server on 127.0.0.1. A request can carry the name of the test before it:\n" +
                        trap.requests.joinToString("\n") { "  $it" },
                )
            }
        }
    }
}
