package hu.laurel.sqlpulse.testing

import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * A loopback TCP server that runs [handle] for every connection, each on its own daemon thread.
 *
 * The far end of a tunnel in the tests that need no database: an echo server proves bytes flow
 * both ways through a forward, a fake greeting proves what the MySQL probe makes of it.
 */
class LocalServer(private val handle: (Socket) -> Unit) : Closeable {

    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))

    val port: Int get() = socket.localPort

    /** Connections accepted so far. */
    val accepted = AtomicInteger(0)

    init {
        thread(isDaemon = true, name = "local-server-$port") {
            while (!socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                accepted.incrementAndGet()
                thread(isDaemon = true) { client.use { runCatching { handle(it) } } }
            }
        }
    }

    override fun close() = socket.close()

    companion object {
        /** Sends back every byte it receives until the client closes. */
        fun echo(): LocalServer = LocalServer { client ->
            client.getInputStream().copyTo(client.getOutputStream())
        }

        /** Speaks first with [bytes], as MySQL does, then waits for the client to hang up. */
        fun greeting(bytes: ByteArray): LocalServer = LocalServer { client ->
            client.getOutputStream().apply { write(bytes); flush() }
            client.getInputStream().read()
        }

        /** A MySQL protocol-10 initial handshake packet announcing [version]. */
        fun mysqlHandshake(version: String): ByteArray {
            val payload = byteArrayOf(10) + version.toByteArray() + byteArrayOf(0) +
                ByteArray(4) + "12345678".toByteArray() + byteArrayOf(0)
            return packet(payload)
        }

        /** A MySQL ERR packet, which is what a server sends a host it will not talk to. */
        fun mysqlError(code: Int, message: String): ByteArray {
            val payload = byteArrayOf(0xFF.toByte(), (code and 0xFF).toByte(), (code shr 8).toByte()) +
                message.toByteArray()
            return packet(payload)
        }

        private fun packet(payload: ByteArray): ByteArray = byteArrayOf(
            (payload.size and 0xFF).toByte(),
            ((payload.size shr 8) and 0xFF).toByte(),
            ((payload.size shr 16) and 0xFF).toByte(),
            0,
        ) + payload
    }
}

/** Opens a socket to 127.0.0.1:[port], writes [text] and reads the same number of bytes back. */
fun roundTrip(port: Int, text: String, timeoutMs: Int = 10_000): String =
    Socket("127.0.0.1", port).use { socket ->
        socket.soTimeout = timeoutMs
        val bytes = text.toByteArray()
        socket.getOutputStream().apply { write(bytes); flush() }
        val back = ByteArray(bytes.size)
        var read = 0
        while (read < bytes.size) {
            val n = socket.getInputStream().read(back, read, bytes.size - read)
            if (n < 0) break
            read += n
        }
        String(back, 0, read)
    }
