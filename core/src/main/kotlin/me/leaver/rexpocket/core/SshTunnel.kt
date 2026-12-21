package me.leaver.rexpocket.core

import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import com.jcraft.jsch.UIKeyboardInteractive
import com.jcraft.jsch.UserInfo
import kotlinx.coroutines.Dispatchers
import okhttp3.OkHttpClient
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketException
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.EmptyCoroutineContext

/** How to sign in to the machine that runs Rex. Tailscale SSH can authenticate the peer without a password or key. */
data class SshCredentials(
    val password: String? = null,
    val privateKey: String? = null,
    /** The passphrase of [privateKey], when it has one. */
    val passphrase: String? = null,
) {
    override fun toString(): String =
        "SshCredentials(password=${password?.let { "<redacted>" }}, privateKey=${privateKey?.let { "<redacted>" }}, passphrase=${passphrase?.let { "<redacted>" }})"
}

/**
 * A host reached by SSH instead of a Rex port. [hostKey] is the `SHA256:...` fingerprint the person
 * confirmed; null means the next connection must ask before it trusts the machine.
 */
data class SshSettings(
    val host: String,
    val port: Int = 22,
    val user: String,
    val credentials: SshCredentials = SshCredentials(),
    val hostKey: String? = null,
    /** The app's own Tailscale SOCKS port, or 0 when the phone's own network reaches the host. */
    val socksPort: Int = 0,
)

/** Something SSH could not do. The UI turns these into its own words. */
internal open class SshException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** The machine is not the one that was trusted before, or it has not been trusted yet. */
internal class SshHostKeyException(val fingerprint: String, val changed: Boolean) :
    SshException(
        if (changed) "The host key changed to $fingerprint" else "The host key $fingerprint has not been confirmed",
    )

/** The password or key was refused, or the key could not be read. Retrying cannot help. */
internal class SshAuthException(message: String, cause: Throwable? = null) :
    SshException(message, cause)

/** The machine is reachable but cannot run Rex, so there is nothing to talk to. */
internal class SshCommandException(message: String, cause: Throwable? = null) :
    SshException(message, cause)

internal fun Throwable.isFatalConnectionProblem(): Boolean =
    generateSequence(this) { it.cause }.any {
        it is SshHostKeyException || it is SshAuthException || it is SshCommandException
    }

/** `SHA256:...`, the fingerprint OpenSSH prints, over a host's public key blob. */
internal object SshFingerprint {
    fun of(blob: ByteArray): String =
        "SHA256:" + Base64.getEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(blob))
}

/**
 * One host's SSH connection, and the HTTP connections that ride it.
 *
 * Rex serves its API on a Unix socket on the machine, so there is no port to open: each HTTP
 * connection here is an SSH exec channel running `rex __internal dial-stdio`, which joins its
 * standard input and output to that socket. OkHttp speaks its usual HTTP and WebSocket over the
 * channel as if it were a socket, so the rest of the app does not know the transport changed.
 */
class SshTunnel(
    private val settings: SshSettings,
    private val trace: (String) -> Unit = {},
    private val baseHttp: OkHttpClient? = null,
) : Closeable {
    private class InflightConnect(val generation: Long) {
        val future = CompletableFuture<Session>()
        var session: Session? = null
        var socket: Socket? = null
    }

    private val closed = AtomicBoolean(false)
    // Short non-I/O lock serializing state transitions of session, in-flight handshake, and generation.
    private val lock = Any()
    private var session: Session? = null
    private var inflight: InflightConnect? = null
    private var resetGeneration: Long = 0L
    private var lastFailure: SshException? = null
    @Volatile private var client: OkHttpClient? = null

    private fun httpClient(): OkHttpClient {
        if (closed.get()) throw SshException("The SSH connection is closed")
        return client ?: synchronized(this) {
            if (closed.get()) throw SshException("The SSH connection is closed")
            client ?: (baseHttp?.newBuilder() ?: OkHttpClient.Builder())
                .socketFactory(ChannelSocketFactory())
                .proxy(Proxy.NO_PROXY)
                // Each Rex connection is its own exec channel; maxIdleConnections = 0 closes idle
                // channels immediately in RealConnectionPool.connectionBecameIdle. Keep-alive must
                // stay at a normal interval (not 1 ns): OkHttp's closeConnections() returns
                // keepAliveDurationNs while any connection is in use, so 1 ns busy-spins TaskRunner.
                .connectionPool(okhttp3.ConnectionPool(0, 5, TimeUnit.MINUTES))
                .connectTimeout(CONNECT_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .writeTimeout(0, TimeUnit.MILLISECONDS)
                // Keep WebSocket pings enabled alongside JSch serverAliveInterval so a hung remote
                // `rex` exec channel (or FileUpload backpressure) is detected even while SSH stays up.
                .pingInterval(30, TimeUnit.SECONDS)
                // A failure here is the host's answer, not a flaky route: the app retries on its own.
                .retryOnConnectionFailure(false)
                .build()
                .also { client = it }
        }
    }

    /** The client every Rex connection over this SSH host uses. */
    fun http(): OkHttpClient = httpClient()

    /** The last transport failure, when OkHttp reduced it to "exhausted all routes" and lost the
     * reason. A missing `rex`, a refused key or a changed host key still reaches the screen.
     */
    internal fun lastFailure(): SshException? = synchronized(lock) { lastFailure }

    private fun setLastFailure(failure: SshException?) {
        synchronized(lock) { lastFailure = failure }
    }

    /** Clears any prior error once a live exec channel actually exchanges Rex bytes. */
    private fun clearLastFailure() {
        synchronized(lock) { lastFailure = null }
    }

    /**
     * Drops the current or in-flight SSH session without blocking the caller (safe from the main
     * thread) so the next channel opens a fresh TCP + SSH handshake instead of waiting out a
     * timeout on a vanished network.
     */
    fun resetSession() {
        val detached = detachSessions("The SSH session was reset") ?: return
        trace("ssh: resetting session to ${settings.user}@${settings.host}")
        Dispatchers.IO.dispatch(EmptyCoroutineContext) {
            closeDetached(detached.first, detached.second)
        }
    }

    private fun detachSessions(reason: String): Pair<Session?, InflightConnect?>? {
        val (established, pending) = synchronized(lock) {
            resetGeneration += 1L
            val curInflight = inflight
            inflight = null
            val curSession = session.also { session = null }
            curSession to curInflight
        }
        pending?.future?.completeExceptionally(SshException(reason))
        return if (established == null && pending == null) null else established to pending
    }

    private fun closeDetached(established: Session?, pending: InflightConnect?) {
        val (inflightSession, inflightSocket) = synchronized(lock) {
            val s = pending?.session.also { pending?.session = null }
            val sock = pending?.socket.also { pending?.socket = null }
            s to sock
        }
        runCatching { inflightSocket?.close() }
        runCatching { inflightSession?.disconnect() }
        runCatching { established?.disconnect() }
    }

    /**
     * Opens one exec channel to `rex __internal dial-stdio`. The session is shared by every channel;
     * a session that died under the network is replaced once before the failure is reported.
     */
    private fun openChannel(timeoutMs: Int, stderr: OutputStream): ChannelExec {
        val channelTimeout = minOf(timeoutMs, CHANNEL_OPEN_TIMEOUT_MS)
        var current = connectSingleFlight()
        try {
            return channel(current, channelTimeout, stderr)
        } catch (e: JSchException) {
            // A session can still say it is connected after the network under it went away; replacing
            // it once is cheap, and the next attempt is what tells a dead session from a refusal.
            trace("ssh: opening a channel on the session to ${settings.user}@${settings.host} failed: ${e.message}")
            val stale = synchronized(lock) {
                if (session === current) {
                    session = null
                    current
                } else {
                    null
                }
            }
            runCatching { stale?.disconnect() }
            current = connectSingleFlight()
            try {
                return channel(current, channelTimeout, stderr)
            } catch (next: JSchException) {
                throw classify(next).also(::setLastFailure)
            }
        }
    }

    /** Connects when there is no live session, coalescing concurrent callers without holding [lock] over I/O. */
    private fun connectSingleFlight(): Session {
        var existing: CompletableFuture<Session>? = null
        var owned: InflightConnect? = null
        var stale: Session? = null
        synchronized(lock) {
            val cur = session
            if (cur != null && cur.isConnected) {
                return cur
            }
            val active = inflight
            if (active != null) {
                existing = active.future
            } else {
                if (closed.get()) throw SshException("The SSH connection is closed")
                if (cur != null) {
                    session = null
                    stale = cur
                }
                lastFailure = null
                owned = InflightConnect(resetGeneration).also { inflight = it }
            }
        }
        existing?.let { future ->
            return try {
                future.get()
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw InterruptedIOException("Interrupted while connecting to SSH").apply { initCause(e) }
            } catch (e: ExecutionException) {
                throw e.cause ?: e
            }
        }
        val mine = checkNotNull(owned)
        val result = runCatching {
            stale?.let { runCatching { it.disconnect() } }
            connectAttempt(mine)
        }
        synchronized(lock) { if (inflight === mine) inflight = null }
        return result.fold(
            onSuccess = { connected ->
                mine.future.complete(connected)
                connected
            },
            onFailure = { t ->
                mine.future.completeExceptionally(t)
                throw t
            },
        )
    }

    /** Executes one SSH handshake without holding [lock] during I/O; stale generations never touch shared state. */
    private fun connectAttempt(attempt: InflightConnect): Session {
        val generation = attempt.generation
        fun recordFailure(failure: SshException): SshException {
            synchronized(lock) {
                if (resetGeneration == generation && !closed.get()) lastFailure = failure
            }
            return failure
        }

        val jsch = JSch()
        val startedAt = System.nanoTime()
        val next = try {
            val credentials = settings.credentials
            if (!credentials.privateKey.isNullOrBlank()) {
                val keyBytes = credentials.privateKey.toByteArray(Charsets.UTF_8)
                val passphrase = credentials.passphrase?.takeIf { it.isNotEmpty() }?.toByteArray(Charsets.UTF_8)
                try {
                    jsch.addIdentity("rexpocket", keyBytes, null, passphrase)
                } catch (e: JSchException) {
                    throw recordFailure(SshAuthException("The private key could not be read: ${e.message}", e))
                } finally {
                    keyBytes.fill(0)
                    passphrase?.fill(0)
                }
            }
            val hostKeys = HostKeys()
            val socketFactory = TunnelSocketFactory(attempt)
            val candidate = jsch.getSession(settings.user, settings.host, settings.port)
            candidate.setConfig("StrictHostKeyChecking", "yes")
            // Only the methods this host has a credential for. A password-only host would otherwise
            // spend its retry budget on public keys it does not have and disconnect the connection.
            candidate.setConfig(
                "PreferredAuthentications",
                when {
                    !credentials.privateKey.isNullOrBlank() && !credentials.password.isNullOrEmpty() ->
                        "publickey,password,keyboard-interactive"
                    !credentials.privateKey.isNullOrBlank() -> "publickey"
                    !credentials.password.isNullOrEmpty() -> "password,keyboard-interactive"
                    else -> "" // JSch tries SSH none authentication before these fallback methods.
                },
            )
            candidate.setHostKeyRepository(hostKeys)
            candidate.setSocketFactory(socketFactory)
            candidate.setServerAliveInterval(SERVER_ALIVE_INTERVAL_MS)
            candidate.setServerAliveCountMax(SERVER_ALIVE_COUNT_MAX)
            if (!credentials.password.isNullOrEmpty()) {
                val passwordBytes = credentials.password.toByteArray(Charsets.UTF_8)
                try {
                    candidate.setPassword(passwordBytes)
                } finally {
                    passwordBytes.fill(0)
                }
                candidate.setUserInfo(Passwords(credentials.password))
            }
            val registered = synchronized(lock) {
                if (resetGeneration != generation || closed.get()) {
                    false
                } else {
                    attempt.session = candidate
                    true
                }
            }
            if (!registered) {
                runCatching { candidate.disconnect() }
                throw SshException("The SSH session was reset")
            }
            try {
                candidate.connect(CONNECT_TIMEOUT_MS)
            } catch (e: JSchException) {
                val seen = hostKeys.seen
                runCatching { candidate.disconnect() }
                if (seen != null && seen != settings.hostKey) {
                    trace("ssh: ${settings.host}: host key ${if (settings.hostKey == null) "not confirmed" else "changed"}")
                    throw recordFailure(SshHostKeyException(seen, changed = !settings.hostKey.isNullOrBlank()))
                }
                val failure = classify(e)
                trace("ssh: ${settings.user}@${settings.host}:${settings.port} failed after ${elapsed(startedAt)}ms: ${failure.message}")
                throw recordFailure(failure)
            } finally {
                candidate.setUserInfo(null)
                synchronized(lock) {
                    if (attempt.session === candidate) attempt.session = null
                    attempt.socket = null
                }
            }
            candidate
        } finally {
            runCatching { jsch.removeAllIdentity() }
        }
        val (installed, replaced) = synchronized(lock) {
            if (resetGeneration != generation || closed.get()) {
                false to null
            } else {
                val prev = session
                session = next
                true to prev
            }
        }
        if (replaced != null && replaced !== next) {
            Dispatchers.IO.dispatch(EmptyCoroutineContext) { runCatching { replaced.disconnect() } }
        }
        if (!installed) {
            runCatching { next.disconnect() }
            throw SshException("The SSH session was reset")
        }
        trace("ssh: ${settings.user}@${settings.host}:${settings.port} connected after ${elapsed(startedAt)}ms")
        return next
    }

    private fun channel(session: Session, timeoutMs: Int, stderr: OutputStream): ChannelExec {
        val channel = session.openChannel("exec") as ChannelExec
        channel.setCommand(REMOTE_COMMAND)
        channel.setErrStream(stderr)
        channel.connect(timeoutMs)
        return channel
    }

    private fun classify(e: JSchException): SshException {
        val message = e.message.orEmpty()
        val lower = message.lowercase()
        val auth = lower.contains("auth fail") || lower.contains("auth cancel") ||
            lower.contains("userauth") || lower.contains("privatekey") ||
            lower.contains("passphrase") || lower.contains("invalid key")
        return if (auth) SshAuthException(humanAuth(message), e) else SshException(message, e)
    }

    private fun humanAuth(message: String): String = when {
        message.contains("Passphrase", ignoreCase = true) -> "The key's passphrase was refused"
        message.contains("privatekey", ignoreCase = true) || message.contains("invalid key", ignoreCase = true) ->
            "The private key could not be used"
        else -> "The password or key was refused"
    }

    private fun elapsed(since: Long) = (System.nanoTime() - since) / 1_000_000

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        detachSessions("The SSH tunnel was closed")?.let { (established, pending) ->
            closeDetached(established, pending)
        }
        val existing = synchronized(this) {
            client.also { client = null }
        }
        existing?.connectionPool?.evictAll()
        if (baseHttp == null) {
            existing?.dispatcher?.executorService?.shutdown()
        }
    }

    private inner class ChannelSocketFactory : javax.net.SocketFactory() {
        override fun createSocket(): Socket = ChannelSocket(this@SshTunnel)

        override fun createSocket(host: String, port: Int): Socket =
            createSocket().apply { connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS) }

        override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
            createSocket().apply { connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS) }

        override fun createSocket(address: InetAddress, port: Int): Socket =
            createSocket().apply { connect(InetSocketAddress(address, port), CONNECT_TIMEOUT_MS) }

        override fun createSocket(
            address: InetAddress,
            port: Int,
            localAddress: InetAddress,
            localPort: Int,
        ): Socket = createSocket().apply { connect(InetSocketAddress(address, port), CONNECT_TIMEOUT_MS) }
    }

    /** The machine as seen by JSch: the phone's network, or the app's Tailscale node when asked. */
    private inner class TunnelSocketFactory(private val attempt: InflightConnect) : com.jcraft.jsch.SocketFactory {
        override fun createSocket(host: String, port: Int): Socket {
            val socket = if (settings.socksPort > 0) {
                Socket(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", settings.socksPort)))
            } else {
                Socket()
            }
            val registered = synchronized(lock) {
                if (resetGeneration != attempt.generation || closed.get()) {
                    false
                } else {
                    attempt.socket = socket
                    true
                }
            }
            if (!registered) {
                runCatching { socket.close() }
                throw SocketException("The SSH session was reset")
            }
            // Through the tailnet the name is MagicDNS's to resolve, not the phone's.
            // Strip brackets from IPv6 literals so SOCKS5 / InetSocketAddress do not double-bracket.
            val dialHost = host.trim('[', ']')
            val address = if (settings.socksPort > 0) InetSocketAddress.createUnresolved(dialHost, port)
            else InetSocketAddress(dialHost, port)
            try {
                socket.connect(address, CONNECT_TIMEOUT_MS)
                socket.tcpNoDelay = true
                socket.keepAlive = true
                return socket
            } catch (e: IOException) {
                synchronized(lock) { if (attempt.socket === socket) attempt.socket = null }
                runCatching { socket.close() }
                throw e
            }
        }

        override fun getInputStream(socket: Socket): InputStream = socket.getInputStream()

        override fun getOutputStream(socket: Socket): OutputStream = socket.getOutputStream()
    }

    /** Trust on first use, then pin: the tunnel only accepts the key this host was saved with. */
    private inner class HostKeys : HostKeyRepository {
        @Volatile var seen: String? = null

        override fun check(host: String, key: ByteArray): Int {
            val fingerprint = SshFingerprint.of(key)
            seen = fingerprint
            val pinned = settings.hostKey
            return when {
                pinned.isNullOrBlank() -> HostKeyRepository.NOT_INCLUDED
                pinned == fingerprint -> HostKeyRepository.OK
                else -> HostKeyRepository.CHANGED
            }
        }

        override fun add(hostkey: HostKey?, userinfo: UserInfo?) = Unit
        override fun remove(host: String?, type: String?) = Unit
        override fun remove(host: String?, type: String?, key: ByteArray?) = Unit
        override fun getKnownHostsRepositoryID(): String = "RexPocket"
        override fun getHostKey(): Array<HostKey> = emptyArray()
        override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
    }

    internal class Passwords(
        private val password: String?,
    ) : UserInfo, UIKeyboardInteractive {
        private var used = false

        override fun getPassphrase(): String? = null
        override fun getPassword(): String? = password
        override fun promptPassword(message: String?): Boolean = !password.isNullOrEmpty()
        override fun promptPassphrase(message: String?): Boolean = false
        override fun promptYesNo(message: String?): Boolean = false
        override fun showMessage(message: String?) = Unit

        override fun promptKeyboardInteractive(
            destination: String?,
            name: String?,
            instruction: String?,
            prompt: Array<out String>?,
            echo: BooleanArray?,
        ): Array<String>? {
            val pwd = password?.takeIf { it.isNotEmpty() } ?: return null
            val prompts = prompt ?: return emptyArray()
            if (prompts.isEmpty()) return emptyArray()
            if (used || prompts.size != 1 || echo?.getOrNull(0) != false) return null
            val rawPrompt = prompts[0]
            // Strip OpenSSH PAM's leading "user@host's " or "(user@host) " prefix so hostnames like "code-server" are not rejected.
            val promptLabel = rawPrompt.substringAfterLast("'s ").substringAfterLast(") ")
            val isPasswordPrompt = PASSWORD_PROMPT.containsMatchIn(promptLabel)
            val isSensitiveOrMfa = MFA_OR_CHANGE_PROMPT.containsMatchIn(promptLabel) ||
                (!name.isNullOrBlank() && MFA_OR_CHANGE_PROMPT.containsMatchIn(name)) ||
                (!instruction.isNullOrBlank() && MFA_OR_CHANGE_PROMPT.containsMatchIn(instruction))
            if (!isPasswordPrompt || isSensitiveOrMfa) return null
            used = true
            return arrayOf(pwd)
        }
    }

    /** The command a phone runs over SSH to reach the server on that machine. */
    companion object {
        const val CONNECT_TIMEOUT_MS = 20_000
        const val CHANNEL_OPEN_TIMEOUT_MS = 5_000
        private const val SERVER_ALIVE_INTERVAL_MS = 30_000
        private const val SERVER_ALIVE_COUNT_MAX = 2
        private val PASSWORD_PROMPT = Regex("\\b(?:password|passphrase)\\b", RegexOption.IGNORE_CASE)
        private val MFA_OR_CHANGE_PROMPT =
            Regex("\\b(?:one-time|otp|verification|token|code|new|current)\\b", RegexOption.IGNORE_CASE)

        /**
         * `rex server install` puts the binary in `~/.local/bin`, which a non-interactive shell does
         * not always have on its PATH, so the command looks there itself before giving up.
         */
        internal const val REMOTE_COMMAND =
            "exec /bin/sh -c 'command -v rex >/dev/null 2>&1 && exec rex __internal dial-stdio; " +
                "for p in \"\$HOME/.local/bin/rex\" /usr/local/bin/rex /usr/bin/rex; do " +
                "if [ -x \"\$p\" ]; then exec \"\$p\" __internal dial-stdio; fi; done; " +
                "echo \"rex was not found on this machine\" >&2; exit 127'"
    }

    init {
        configureJsch()
    }

    private class OpenChannel(val channel: ChannelExec, val input: InputStream, val output: OutputStream)

    /** A socket whose bytes are one exec channel, enough of [Socket] for OkHttp. */
    private inner class ChannelSocket(private val tunnel: SshTunnel) : Socket() {
        @Volatile private var open: OpenChannel? = null
        @Volatile private var closed = false
        private val stderr = Stderr { text ->
            tunnel.setLastFailure(SshCommandException(text))
        }

        override fun connect(endpoint: SocketAddress?, timeout: Int) {
            if (closed) throw SocketException("The socket is closed")
            val ch = tunnel.openChannel(if (timeout > 0) timeout else CONNECT_TIMEOUT_MS, stderr)
            // OkHttp 5's WebSocketWriter and Http1ExchangeCodec flush after each frame/request,
            // so passing JSch's channel output stream directly lets Okio's 8 KB segments coalesce
            // up to JSch's channel packet size instead of encrypting every write separately.
            val next = try {
                OpenChannel(ch, Ending(ch.getInputStream()), ch.getOutputStream())
            } catch (e: Throwable) {
                runCatching { ch.disconnect() }
                throw e
            }
            val installed = synchronized(this) {
                if (closed) {
                    false
                } else {
                    open = next
                    true
                }
            }
            if (!installed) {
                runCatching { ch.disconnect() }
                throw SocketException("The socket is closed")
            }
            trace("ssh: channel open")
        }

        override fun getInputStream(): InputStream =
            open?.input ?: throw SocketException("The SSH channel is not open")

        override fun getOutputStream(): OutputStream =
            open?.output ?: throw SocketException("The SSH channel is not open")

        override fun setSoTimeout(timeout: Int) {
            // Rex's connections are idle for minutes at a time and its WebSockets run their own
            // ping; a read timeout here would cut a healthy pane. OkHttp asks for 0 too.
        }

        override fun setTcpNoDelay(on: Boolean) = Unit
        override fun setKeepAlive(on: Boolean) = Unit
        override fun setSoLinger(on: Boolean, linger: Int) = Unit

        override fun close() {
            val prev = synchronized(this) {
                closed = true
                open.also { open = null }
            }
            if (prev != null) {
                Dispatchers.IO.dispatch(EmptyCoroutineContext) { runCatching { prev.channel.disconnect() } }
            }
        }

        override fun isConnected(): Boolean = open != null && !closed
        override fun isClosed(): Boolean = closed || open?.channel?.isClosed == true
        override fun isInputShutdown(): Boolean = closed
        override fun isOutputShutdown(): Boolean = closed
        override fun shutdownInput() = Unit
        override fun shutdownOutput() = Unit

        override fun getInetAddress(): InetAddress = InetAddress.getLoopbackAddress()
        override fun getLocalAddress(): InetAddress = InetAddress.getLoopbackAddress()
        override fun getLocalPort(): Int = 0
        override fun getRemoteSocketAddress(): SocketAddress =
            InetSocketAddress.createUnresolved(tunnel.settings.host.trim('[', ']'), tunnel.settings.port)
        override fun getLocalSocketAddress(): SocketAddress = InetSocketAddress(InetAddress.getLoopbackAddress(), 0)
        override fun toString(): String = "ssh:${tunnel.settings.user}@${tunnel.settings.host}:${tunnel.settings.port}"

        /**
         * Rex's own words when the remote command stopped. A channel that ends with nothing to say
         * is a normal end of the HTTP connection (returns null so [Ending.read] returns -1).
         */
        private fun ended(): IOException? {
            val text = stderr.text()
            if (text.isBlank()) return null
            trace("ssh: remote command said: $text")
            val lower = text.lowercase()
            if (looksLikeMissingRex(lower)) {
                return SshCommandException(text).also(tunnel::setLastFailure)
            }
            return IOException(text)
        }

        private inner class Ending(private val raw: InputStream) : InputStream() {
            private var seenBytes = false

            private fun markHealthy() {
                if (!seenBytes) {
                    seenBytes = true
                    tunnel.clearLastFailure()
                }
            }

            override fun read(): Int {
                val byte = raw.read()
                if (byte < 0 && !closed) ended()?.let { throw it }
                if (byte >= 0) markHealthy()
                return byte
            }

            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                val count = raw.read(bytes, offset, length)
                if (count < 0 && !closed) ended()?.let { throw it }
                if (count > 0) markHealthy()
                return count
            }

            override fun available(): Int = runCatching { raw.available() }.getOrDefault(0)
            override fun close() {
                runCatching { raw.close() }
                this@ChannelSocket.close()
            }
        }
    }

    /** The last few kilobytes the remote command wrote to its error stream, for a useful failure. */
    internal class Stderr(private val limit: Int = 4096, private val onText: (String) -> Unit = {}) : OutputStream() {
        private val bytes = ByteArrayOutputStream()
        private var reported = false

        @Synchronized
        override fun write(b: Int) {
            if (bytes.size() < limit) {
                bytes.write(b)
                if (b == '\n'.code || bytes.size() == limit) report()
            }
        }

        @Synchronized
        override fun write(b: ByteArray, off: Int, len: Int) {
            val room = limit - bytes.size()
            if (room <= 0 || len <= 0) return
            val n = minOf(len, room)
            bytes.write(b, off, n)
            if (reported) return
            if (bytes.size() == limit || (off until off + n).any { b[it] == '\n'.code.toByte() }) {
                report()
            }
        }

        @Synchronized
        override fun close() = report()

        @Synchronized
        fun text(): String = bytes.toString(Charsets.UTF_8.name()).trim()

        /** The first moment the message says Rex is missing, before OkHttp may swallow the channel. */
        private fun report() {
            if (reported) return
            val text = bytes.toString(Charsets.UTF_8.name())
            if (looksLikeMissingRex(text.lowercase())) {
                reported = true
                onText(text.trim())
            }
        }
    }
}

/** What a remote shell says when it cannot find or run the Rex binary. */
private fun looksLikeMissingRex(lower: String): Boolean =
    lower.contains("rex was not found") || lower.contains("command not found") ||
        lower.contains("unknown command") || lower.contains("unknown flag")

/** JSch's Android-usable Ed25519, wired in before any connection is made. */
private val jschConfigLock = Any()
private var jschConfigured = false

internal fun configureJsch() {
    synchronized(jschConfigLock) {
        if (jschConfigured) return
        // JSch names signature classes after the algorithm itself, and uses two key names: one to
        // generate, one to derive a public key from an OpenSSH private key.
        JSch.setConfig("ssh-ed25519", Ed25519Signature::class.java.name)
        JSch.setConfig("keypairgen.eddsa", Ed25519KeyPairGen::class.java.name)
        JSch.setConfig("keypairgen_fromprivate.eddsa", Ed25519KeyPairGen::class.java.name)
        JSch.setConfig("xdh", X25519KeyAgreement::class.java.name)
        // Prefer X25519 (native via Conscrypt on API 34+ and JDK 11+); Android ignores JSch's MRJAR
        // META-INF/versions/11 entry, so X25519KeyAgreement supplies the same JCA XDH bridge.
        JSch.setConfig(
            "kex",
            "curve25519-sha256,curve25519-sha256@libssh.org," +
                "ecdh-sha2-nistp256,ecdh-sha2-nistp384,ecdh-sha2-nistp521," +
                "diffie-hellman-group14-sha256,diffie-hellman-group16-sha512,diffie-hellman-group18-sha512",
        )
        jschConfigured = true
    }
}
