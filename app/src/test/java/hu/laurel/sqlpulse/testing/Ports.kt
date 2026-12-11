package hu.laurel.sqlpulse.testing

import java.net.BindException
import java.net.InetSocketAddress
import java.net.ServerSocket
import org.junit.Assert.fail

/**
 * Fails if something still listens on [port] on the loopback address, e.g. a forward that should
 * have been closed.
 *
 * Binding the port tells this apart more reliably than connecting to it: a connect to a free
 * loopback port can be answered anyway, by a TCP self-connect when the kernel happens to pick the
 * same port as the client's ephemeral one, or by a reset from another socket churning through it
 * while other builds share the machine. A bind only fails while a listener holds the port.
 */
fun assertNothingListensOn(port: Int) {
    try {
        ServerSocket().use { socket ->
            socket.reuseAddress = true
            socket.bind(InetSocketAddress("127.0.0.1", port))
        }
    } catch (stillListening: BindException) {
        fail("something still listens on $port")
    }
}
