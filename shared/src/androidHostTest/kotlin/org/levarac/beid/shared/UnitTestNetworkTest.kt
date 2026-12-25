package org.levarac.beid.shared

import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.URI
import org.junit.Assume
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Pins that this module applies `unit-test-network.gradle.kts`. The test of the
 * same name in `:app` also pins what the proxy answers.
 */
class UnitTestNetworkTest {
    private fun routesTo(url: String): List<Proxy> = ProxySelector.getDefault().select(URI(url))

    @Test
    fun requestsToOtherMachinesGoToTheRefusingProxy() {
        Assume.assumeTrue(
            "BEID_RUN_SEPOLIA_REGISTRY_TEST=1 opens the network for this module",
            System.getenv("BEID_RUN_SEPOLIA_REGISTRY_TEST") != "1",
        )
        listOf("https://ethereum-sepolia-rpc.publicnode.com", "http://operator.example/").forEach { url ->
            val route = routesTo(url).single()
            assertEquals(Proxy.Type.HTTP, route.type(), url)
            assertEquals("127.0.0.1", (route.address() as InetSocketAddress).hostString, url)
        }
    }

    @Test
    fun requestsToAStubServerOnThisMachineStayDirect() {
        listOf("http://127.0.0.1:8080/", "http://localhost:8080/", "http://[::1]:8080/").forEach { url ->
            assertEquals(listOf(Proxy.NO_PROXY), routesTo(url), url)
        }
    }
}
