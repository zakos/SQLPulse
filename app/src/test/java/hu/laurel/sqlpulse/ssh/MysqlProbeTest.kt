package hu.laurel.sqlpulse.ssh

import hu.laurel.sqlpulse.testing.LocalServer
import java.net.ConnectException
import java.net.ServerSocket
import java.net.SocketTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The MySQL greeting check (§7.1, §7.2) against fake greetings; TunnelDatabaseIntegrationTest
 * probes real servers through a tunnel.
 */
class MysqlProbeTest {

    @Test
    fun `the version is read off a protocol 10 handshake`() {
        LocalServer.greeting(LocalServer.mysqlHandshake("8.0.36-0ubuntu0.22.04.1")).use { server ->
            assertEquals("8.0.36-0ubuntu0.22.04.1", MysqlProbe.serverVersion(server.port))
        }
        LocalServer.greeting(LocalServer.mysqlHandshake("5.5.5-10.11.6-MariaDB")).use { server ->
            // The "5.5.5-" MariaDB puts in front for old clients is not its version.
            assertEquals("10.11.6-MariaDB", MysqlProbe.serverVersion(server.port, host = "127.0.0.1"))
        }
        // A real 5.5.5 stays what it is.
        LocalServer.greeting(LocalServer.mysqlHandshake("5.5.5-log")).use { server ->
            assertEquals("5.5.5-log", MysqlProbe.serverVersion(server.port))
        }
    }

    @Test
    fun `a refusal packet is reported with the server's own words`() {
        val refusal = LocalServer.mysqlError(1130, "#HY000Host '10.0.0.5' is not allowed to connect to this MySQL server")
        LocalServer.greeting(refusal).use { server ->
            val error = probeFailure(server.port)
            assertTrue(error.message, error.message!!.contains("is not allowed to connect"))
        }
    }

    @Test
    fun `something that is not MySQL is named as such`() {
        // An SSH server speaks first too; its banner reads as an absurd packet length.
        LocalServer.greeting("SSH-2.0-OpenSSH_9.6\r\n".toByteArray()).use { server ->
            assertTrue(probeFailure(server.port).message!!.contains("unexpected handshake length"))
        }
        // A plausible length with another protocol version.
        val other = byteArrayOf(5, 0, 0, 0, 9, 'x'.code.toByte(), 0, 0, 0)
        LocalServer.greeting(other).use { server ->
            assertTrue(probeFailure(server.port).message!!.contains("does not speak the MySQL protocol"))
        }
        // Protocol 10 without the NUL that ends the version.
        val malformed = byteArrayOf(2, 0, 0, 0, 10, 0)
        LocalServer.greeting(malformed).use { server ->
            assertEquals("malformed handshake", probeFailure(server.port).message)
        }
    }

    @Test
    fun `a server that hangs up at once has sent no handshake`() {
        LocalServer { }.use { server ->
            assertEquals("no handshake from the server", probeFailure(server.port).message)
        }
    }

    @Test(expected = SocketTimeoutException::class)
    fun `a server that never speaks times out`() {
        LocalServer { it.getInputStream().read() }.use { server ->
            MysqlProbe.serverVersion(server.port, timeoutMs = 300)
        }
    }

    @Test(expected = ConnectException::class)
    fun `a closed port fails to connect`() {
        val port = ServerSocket(0).use { it.localPort }
        MysqlProbe.serverVersion(port, timeoutMs = 1_000)
    }

    private fun probeFailure(port: Int): MysqlProbe.ProbeFailed {
        try {
            MysqlProbe.serverVersion(port, timeoutMs = 5_000)
        } catch (e: MysqlProbe.ProbeFailed) {
            return e
        }
        fail("expected the probe to fail")
        error("unreachable")
    }
}
