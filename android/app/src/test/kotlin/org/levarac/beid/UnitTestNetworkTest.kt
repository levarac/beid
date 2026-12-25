package org.levarac.beid

import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.Socket
import java.net.URI
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pins the routes that `unit-test-network.gradle.kts` gives every JVM unit test.
 * Asking for a route opens no connection, and the proxy does not count a request
 * for this machine, so this test never trips the check.
 */
class UnitTestNetworkTest {
    private fun routesTo(url: String): List<Proxy> = ProxySelector.getDefault().select(URI(url))

    @Test
    fun requestsToOtherMachinesGoToTheRefusingProxy() {
        listOf(
            "https://parallax-observation-operator.levarac.workers.dev/",
            "https://ethereum-sepolia-rpc.publicnode.com",
            "http://operator.example/",
        ).forEach { url ->
            val route = routesTo(url).single()
            assertEquals(url, Proxy.Type.HTTP, route.type())
            assertEquals(url, "127.0.0.1", (route.address() as InetSocketAddress).hostString)
        }
    }

    @Test
    fun requestsToAStubServerOnThisMachineStayDirect() {
        listOf("http://127.0.0.1:8080/", "http://localhost:8080/", "http://[::1]:8080/").forEach { url ->
            assertEquals(url, listOf(Proxy.NO_PROXY), routesTo(url))
        }
    }

    @Test
    fun theRefusalNamesOnlyTheHost() {
        listOf(
            "http://127.0.0.1/v1/events/by-code/secret",
            "http://127.0.0.1?code=secret",
            "http://127.0.0.1/?code=secret/more",
            "http://127.0.0.1#secret",
            "http://secret@127.0.0.1/",
        ).forEach { url -> assertEquals(url, "Unit tests must not ask 127.0.0.1", refusalOf(url)) }
        assertEquals("Unit tests must not ask 127.0.0.1:443", refusalOf("127.0.0.1:443", method = "CONNECT"))
    }

    /** Asks the proxy itself, as a client would, and returns the text of its answer. */
    private fun refusalOf(target: String, method: String = "GET"): String {
        val proxy = routesTo("http://operator.example/").single().address() as InetSocketAddress
        return Socket(proxy.hostString, proxy.port).use { socket ->
            socket.soTimeout = 5_000
            socket.getOutputStream().write("$method $target HTTP/1.1\r\n\r\n".toByteArray())
            val answer = socket.getInputStream().bufferedReader().readText()
            assertEquals(target, "HTTP/1.1 403 Refused in unit tests", answer.lineSequence().first())
            answer.substringAfter("\r\n\r\n").trim()
        }
    }
}
