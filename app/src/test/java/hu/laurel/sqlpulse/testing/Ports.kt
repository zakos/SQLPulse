package hu.laurel.sqlpulse.testing

import java.net.BindException
import java.net.InetSocketAddress
import java.net.ServerSocket
import org.junit.Assert.fail

/**
 * Fails if something still listens on [port] on the loopback address a few seconds from now, e.g.
 * a forward that should have been closed.
 *
 * Binding the port tells this apart more reliably than connecting to it: a connect to a free
 * loopback port can be answered anyway, by a TCP self-connect when the kernel happens to pick the
 * same port as the client's ephemeral one. A bind only fails while a listener holds the port.
 *
 * It waits rather than checking once because closing a ServerSocket that another thread is blocked
 * accepting on (sshj's forwarder thread) hands the final close to that thread: for a moment after
 * close() returns the listener can still be there (measured: a connect in that moment is reset).
 */
fun assertNothingListensOn(port: Int, timeoutMs: Long = 5_000) {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (true) {
        try {
            ServerSocket().use { socket ->
                socket.reuseAddress = true
                socket.bind(InetSocketAddress("127.0.0.1", port))
            }
            return
        } catch (stillListening: BindException) {
            if (System.currentTimeMillis() > deadline) fail("something still listens on $port")
            Thread.sleep(20)
        }
    }
}
