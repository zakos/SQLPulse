package hu.laurel.sqlpulse.testing

import java.io.Closeable
import java.net.InetSocketAddress
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PublicKey
import java.util.concurrent.CopyOnWriteArrayList
import org.apache.sshd.common.config.keys.KeyUtils
import org.apache.sshd.common.keyprovider.KeyPairProvider
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.auth.keyboard.DefaultKeyboardInteractiveAuthenticator
import org.apache.sshd.server.auth.keyboard.UserAuthKeyboardInteractiveFactory
import org.apache.sshd.server.auth.password.UserAuthPasswordFactory
import org.apache.sshd.server.auth.pubkey.UserAuthPublicKeyFactory
import org.apache.sshd.server.forward.AcceptAllForwardingFilter
import org.apache.sshd.server.forward.ForwardingFilter
import org.apache.sshd.common.util.net.SshdSocketAddress
import org.apache.sshd.common.session.Session
import org.apache.sshd.server.forward.TcpForwardingFilter

/**
 * A real SSH server (Apache MINA SSHD) inside the test JVM, on an ephemeral loopback port.
 *
 * The tunnel code is a thin layer over sshj, and what can go wrong in it is the conversation with
 * a server: which auth methods are offered, whether a forward is allowed, what host key arrives.
 * A mock of sshj would only replay what the test already believes; this server is a second,
 * independent SSH implementation, so the handshake, the key exchange and the forwarding are real.
 *
 * Every auth method is off unless the test turns it on, exactly as a hardened host would be. Like
 * OpenSSH since 8.8, it refuses SHA-1 RSA signatures ("ssh-rsa") for host keys and user keys alike,
 * and DSA altogether: a client that can only sign that way cannot reach a current server.
 */
class EmbeddedSshServer(
    /** The host key this server presents; a second server with another key plays "the key changed". */
    val hostKey: KeyPair = newRsaKey(),
    private val user: String = USER,
    /** Accepted for "password" and, when [keyboardInteractive] is on, for keyboard-interactive. */
    private val password: String? = null,
    /** Offer plain "password" authentication. Off models a host that only does keyboard-interactive. */
    private val passwordMethod: Boolean = password != null,
    private val keyboardInteractive: Boolean = false,
    private val authorizedKeys: List<PublicKey> = emptyList(),
    /** Whether direct-tcpip (local port forwarding, and therefore a jump through it) is allowed. */
    private val allowForwarding: Boolean = true,
) : Closeable {

    private val server: SshServer = SshServer.setUpDefaultServer()

    /** Every direct-tcpip target a client asked for, so a test can see where a forward went. */
    val forwardRequests: MutableList<String> = CopyOnWriteArrayList()

    /** Users that authenticated, in order. */
    val authenticated: MutableList<String> = CopyOnWriteArrayList()

    val port: Int get() = server.port

    val hostKeyFingerprint: String get() = KeyUtils.getFingerPrint(hostKey.public)

    fun start(): EmbeddedSshServer {
        server.host = "127.0.0.1"
        server.port = 0
        server.keyPairProvider = KeyPairProvider.wrap(hostKey)
        server.signatureFactories = server.signatureFactories.filterNot { it.name == "ssh-rsa" || it.name == "ssh-dss" }
        val methods = buildList {
            if (authorizedKeys.isNotEmpty()) add(UserAuthPublicKeyFactory.INSTANCE)
            if (password != null && passwordMethod) add(UserAuthPasswordFactory.INSTANCE)
            if (password != null && keyboardInteractive) add(UserAuthKeyboardInteractiveFactory.INSTANCE)
        }
        server.userAuthFactories = methods
        server.passwordAuthenticator = org.apache.sshd.server.auth.password.PasswordAuthenticator { u, p, _ ->
            (u == user && p == password).also { if (it) authenticated += u }
        }
        server.keyboardInteractiveAuthenticator = DefaultKeyboardInteractiveAuthenticator.INSTANCE
        server.publickeyAuthenticator = org.apache.sshd.server.auth.pubkey.PublickeyAuthenticator { u, key, _ ->
            (u == user && authorizedKeys.any { KeyUtils.compareKeys(it, key) }).also { if (it) authenticated += u }
        }
        server.forwardingFilter = object : ForwardingFilter by AcceptAllForwardingFilter.INSTANCE {
            override fun canConnect(
                type: TcpForwardingFilter.Type,
                address: SshdSocketAddress,
                session: Session,
            ): Boolean {
                forwardRequests += "${address.hostName}:${address.port}"
                return allowForwarding
            }
        }
        server.start()
        return this
    }

    val address: InetSocketAddress get() = InetSocketAddress("127.0.0.1", port)

    override fun close() {
        runCatching { server.stop(true) }
    }

    companion object {
        const val USER = "tunnel"

        fun newRsaKey(bits: Int = 2048): KeyPair =
            KeyPairGenerator.getInstance("RSA").apply { initialize(bits) }.generateKeyPair()
    }
}
