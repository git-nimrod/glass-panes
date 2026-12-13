package dev.glassworks.sendspin

import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import javax.net.ssl.SSLSocketFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

/** wss:// must use the app's TLS factory (the one with ISRG Root X1 added), not the system default (issue #36). */
class WsClientTlsTest {
    @After fun reset() { WsClient.tlsSocketFactory = null }

    private class Marker : IOException("app factory used")

    /** Fails on purpose the moment it is asked for a TLS socket, so the test sees which factory was used. */
    private class MarkerFactory : SSLSocketFactory() {
        override fun getDefaultCipherSuites(): Array<String> = emptyArray()
        override fun getSupportedCipherSuites(): Array<String> = emptyArray()
        override fun createSocket(s: Socket?, host: String?, port: Int, autoClose: Boolean): Socket = throw Marker()
        override fun createSocket(host: String?, port: Int): Socket = throw Marker()
        override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket = throw Marker()
        override fun createSocket(host: InetAddress?, port: Int): Socket = throw Marker()
        override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket = throw Marker()
    }

    @Test fun wssUsesTheAppsTlsFactory() {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            WsClient.tlsSocketFactory = MarkerFactory()
            try {
                WsClient.connect("wss://127.0.0.1:${server.localPort}/api/websocket", 2_000, 2_000)
                fail("connect should have used the marker factory")
            } catch (e: IOException) {
                val chain = generateSequence<Throwable>(e) { it.cause }.toList()
                assertEquals(true, chain.any { it is Marker })
            }
        }
    }
}
