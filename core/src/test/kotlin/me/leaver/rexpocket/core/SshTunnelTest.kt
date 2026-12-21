package me.leaver.rexpocket.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class SshTunnelTest {
    // RFC 8032, section 7.1, test 1: an empty message and the key pair from the vectors.
    private val seed = hex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60")
    private val publicKey = hex("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a")
    private val signature = hex(
        "e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e06522490155" +
            "5fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b",
    )

    @Test
    fun ed25519SignsTheRfcVector() {
        val signer = Ed25519Signature()
        signer.init()
        signer.setPrvKey(seed)
        signer.update(ByteArray(0))
        assertArrayEquals(signature, signer.sign())

        val verifier = Ed25519Signature()
        verifier.init()
        verifier.setPubKey(publicKey)
        verifier.update(ByteArray(0))
        assertTrue(verifier.verify(signature))

        // SSH carries a signature as two strings; JSch hands the blob to verify.
        val wrapped = sshString("ssh-ed25519".toByteArray()) + sshString(signature)
        val overBlob = Ed25519Signature()
        overBlob.init()
        overBlob.setPubKey(publicKey)
        overBlob.update(ByteArray(0))
        assertTrue(overBlob.verify(wrapped))

        val wrong = Ed25519Signature()
        wrong.init()
        wrong.setPubKey(publicKey)
        wrong.update(byteArrayOf(1))
        assertFalse(wrong.verify(signature))
    }

    @Test
    fun ed25519PublicKeyComesFromItsSeed() {
        val generator = Ed25519KeyPairGen()
        generator.init("Ed25519", seed)
        assertArrayEquals(publicKey, generator.getPub())
        assertArrayEquals(seed, generator.getPrv())
    }

    @Test
    fun aFingerprintReadsLikeOpenssh() {
        // GitHub's published Ed25519 host key and the fingerprint ssh-keygen prints for it.
        val blob = hex("0000000b7373682d6564323535313900000020e32aaa7915ceb9b449d1ba50ea2a28bb1a6e01f90bda245a2d1d87697d18a265")
        assertEquals("SHA256:+DiY3wvvV6TuJJhbpZisF/zLDA0zPMSvHdkr4UvCOqU", SshFingerprint.of(blob))
    }

    @Test
    fun aMissingRexIsRecognisedFromTheRemoteShell() {
        val notes = mutableListOf<String>()
        val stderr = SshTunnel.Stderr { notes += it }
        stderr.write("rex was not found on this machine\n".toByteArray())
        assertEquals(listOf("rex was not found on this machine"), notes)

        val noNewline = mutableListOf<String>()
        SshTunnel.Stderr { noNewline += it }.use {
            it.write("rex was not found on this machine".toByteArray())
        }
        assertEquals(listOf("rex was not found on this machine"), noNewline)

        val quiet = mutableListOf<String>()
        SshTunnel.Stderr { quiet += it }.write("a login shell said hello\n".toByteArray())
        assertTrue(quiet.isEmpty())

        // Runtime socket errors mentioning dial-stdio or no such file must not be treated as a missing binary.
        for (nonMissing in listOf(
            "dial-stdio: connect: no such file or directory\n",
            "no such file or directory\n",
            "rex __internal dial-stdio: broken pipe\n",
        )) {
            val seen = mutableListOf<String>()
            SshTunnel.Stderr { seen += it }.write(nonMissing.toByteArray())
            assertTrue("unexpected missing-rex match for: $nonMissing", seen.isEmpty())
        }
    }

    @Test
    fun sshCredentialsAndGeneratedKeyRedactSecretsInToString() {
        val creds = SshCredentials(password = "p@ss", privateKey = "PRIV-KEY", passphrase = "secret-pass")
        val credsText = creds.toString()
        assertFalse(credsText.contains("p@ss"))
        assertFalse(credsText.contains("PRIV-KEY"))
        assertFalse(credsText.contains("secret-pass"))
        assertTrue(credsText.contains("<redacted>"))

        val settingsText = SshSettings(host = "box", user = "dev", credentials = creds).toString()
        assertFalse(settingsText.contains("p@ss"))
        assertFalse(settingsText.contains("PRIV-KEY"))
        assertFalse(settingsText.contains("secret-pass"))
    }

    @Test
    fun closedTunnelRefusesToCreateHttpClient() {
        val tunnel = SshTunnel(SshSettings(host = "127.0.0.1", port = 22, user = "test"))
        tunnel.close()
        val error = runCatching { tunnel.http() }.exceptionOrNull()
        assertTrue("expected SshException after close, got $error", error is SshException)
    }

    @Test
    fun aHostKeyFailureSaysWhichFailureItIs() {
        val unknown = SshHostKeyException("SHA256:new", changed = false).toProblem()
        assertEquals(Trouble.SshHostKeyUnknown, unknown.trouble)
        assertEquals("SHA256:new", unknown.detail)
        assertTrue(SshHostKeyException("SHA256:new", changed = false).isFatalConnectionProblem())

        val changed = SshHostKeyException("SHA256:other", changed = true).toProblem()
        assertEquals(Trouble.SshHostKeyChanged, changed.trouble)

        assertEquals(Trouble.SshAuth, SshAuthException("The password was refused").toProblem().trouble)
        assertEquals(Trouble.SshCommand, SshCommandException("rex was not found").toProblem().trouble)
    }

    @Test
    fun resetSessionInterruptsStalledHandshakeWithoutBlockingCaller() = runBlocking {
        ServerSocket(0).use { server ->
            val accepted = CopyOnWriteArrayList<Socket>()
            val acceptor = thread(isDaemon = true) {
                runCatching {
                    while (!server.isClosed) accepted += server.accept()
                }
            }
            val tunnel = SshTunnel(
                SshSettings(
                    host = "127.0.0.1",
                    port = server.localPort,
                    user = "test",
                    credentials = SshCredentials(password = "secret"),
                ),
            )
            try {
                val dial = async(Dispatchers.IO) {
                    runCatching {
                        tunnel.http().newCall(Request.Builder().url("http://127.0.0.1:7297/llms.txt").build()).execute().close()
                    }.exceptionOrNull()
                }
                withTimeout(5_000) {
                    while (accepted.isEmpty()) delay(20)
                }
                val resetStart = System.nanoTime()
                tunnel.resetSession()
                val resetElapsedMs = (System.nanoTime() - resetStart) / 1_000_000L
                assertTrue("resetSession blocked caller for ${resetElapsedMs}ms", resetElapsedMs < 500L)

                val error = withTimeout(5_000) { dial.await() }
                assertTrue("expected stalled SSH handshake to fail promptly after reset, got $error", error != null)
            } finally {
                tunnel.close()
                accepted.forEach { runCatching { it.close() } }
                runCatching { server.close() }
                acceptor.join(500)
            }
        }
    }

    /**
     * A real host, when one is named: `REX_SSH_HOST`, `REX_SSH_USER`, `REX_SSH_KEY` (a private key
     * file), and optionally `REX_SSH_PORT` and `REX_SSH_HOST_KEY` (a `SHA256:` fingerprint). Without
     * the key, the first connection must ask, and the test pins what it saw and connects again.
     */
    @Test
    fun reachesRexOverARealHost() {
        val host = System.getenv("REX_SSH_HOST")
        val user = System.getenv("REX_SSH_USER")
        val keyFile = System.getenv("REX_SSH_KEY")?.let(::File)
        val password = System.getenv("REX_SSH_PASSWORD")?.takeIf { it.isNotEmpty() }
        assumeTrue(
            "set REX_SSH_HOST, REX_SSH_USER and REX_SSH_KEY or REX_SSH_PASSWORD to run this against a real SSH host",
            !host.isNullOrBlank() && !user.isNullOrBlank() && (keyFile?.isFile == true || password != null),
        )
        val port = System.getenv("REX_SSH_PORT")?.toIntOrNull() ?: 22
        val settings = SshSettings(
            host = host!!,
            port = port,
            user = user!!,
            credentials = SshCredentials(
                privateKey = keyFile?.takeIf { it.isFile }?.readText(),
                passphrase = System.getenv("REX_SSH_KEY_PASSPHRASE")?.takeIf { it.isNotEmpty() },
                password = password,
            ),
            hostKey = System.getenv("REX_SSH_HOST_KEY")?.takeIf { it.isNotBlank() },
            socksPort = System.getenv("REX_SSH_SOCKS")?.toIntOrNull() ?: 0,
        )

        val pinned = settings.hostKey ?: run {
            val first = SshTunnel(settings)
            val seen = try {
                first.http().newCall(Request.Builder().url("http://127.0.0.1:7297/llms.txt").build()).execute().use { it.code }
                null
            } catch (e: Exception) {
                e
            } finally {
                first.close()
            }
            assertTrue("expected the host key to need confirmation, got $seen", seen is SshHostKeyException)
            (seen as SshHostKeyException).fingerprint
        }

        // A wrong pin must reach the screen as a host-key problem, through OkHttp and RexClient.
        val wrongPin = SshTunnel(settings.copy(hostKey = "SHA256:not-the-key"))
        val wrongClient = RexClient.forSsh(wrongPin)
        try {
            val failure = runCatching {
                runBlocking { wrongClient.connect(Endpoint(host, port, plaintext = true, sshUser = user)) }
            }.exceptionOrNull()
            assertTrue("expected a host-key failure, got $failure", failure != null)
            assertEquals(Trouble.SshHostKeyChanged, failure!!.toProblem().trouble)
            assertTrue(failure.isFatalConnectionProblem())
        } finally {
            wrongClient.close()
            wrongPin.close()
        }

        val tunnel = SshTunnel(settings.copy(hostKey = pinned))
        val client = RexClient.forSsh(tunnel)
        try {
            runBlocking {
                withTimeout(TimeUnit.SECONDS.toMillis(30)) {
                    val welcome = client.connect(Endpoint(host, port, plaintext = true, sshUser = user))
                    assertTrue(welcome.clientId.isNotBlank())
                    val boot = client.call("session.bootstrap", JSONObject().put("event_scope", "all"))
                    assertTrue(boot.has("attach_all"))
                }
            }
        } finally {
            client.close()
            tunnel.close()
        }
    }

    @Test
    fun ed25519KeyPairGenerationAndInspectionRoundTrip() {
        val privateKey = SshKeyPair.generateEd25519()
        assertTrue(privateKey.startsWith("-----BEGIN OPENSSH PRIVATE KEY-----"))
        assertTrue(privateKey.trimEnd().endsWith("-----END OPENSSH PRIVATE KEY-----"))

        val summary = SshKeyPair.inspect(privateKey, comment = "pixel-phone")
        assertTrue(summary != null)
        assertTrue(summary!!.publicKey!!.startsWith("ssh-ed25519 "))
        assertTrue(summary.publicKey.endsWith(" pixel-phone"))
        assertTrue(summary.fingerprint!!.startsWith("SHA256:"))
        assertEquals("Ed25519", summary.algorithm)
        assertTrue(summary.passphraseValid)

        // JSch must accept the generated OpenSSH v1 private key directly as an identity.
        val jsch = com.jcraft.jsch.JSch()
        jsch.addIdentity("generated", privateKey.toByteArray(Charsets.UTF_8), null, null)

        // Regenerating must produce a distinct key pair.
        val regenerated = SshKeyPair.generateEd25519()
        val regeneratedSummary = SshKeyPair.inspect(regenerated, comment = "pixel-phone")!!
        assertTrue(privateKey != regenerated)
        assertTrue(summary.publicKey != regeneratedSummary.publicKey)
        assertTrue(summary.fingerprint != regeneratedSummary.fingerprint)
    }

    @Test
    fun ed25519KeyPairWithPassphraseValidatesSecret() {
        configureJsch()
        val jschGen = com.jcraft.jsch.JSch()
        val pair = com.jcraft.jsch.KeyPair.genKeyPair(jschGen, com.jcraft.jsch.KeyPair.ED25519)
        val keyOut = java.io.ByteArrayOutputStream()
        try {
            pair.writeOpenSSHv1PrivateKey(keyOut, "correct horse".toByteArray(Charsets.UTF_8))
        } finally {
            pair.dispose()
        }
        val privateKey = keyOut.toString(Charsets.UTF_8.name())
        assertTrue(privateKey.startsWith("-----BEGIN OPENSSH PRIVATE KEY-----"))

        val withRightPass = SshKeyPair.inspect(
            privateKey,
            passphrase = "correct horse",
            comment = "work",
            verifyPassphrase = true,
        )
        assertTrue(withRightPass != null)
        assertTrue(withRightPass!!.publicKey!!.startsWith("ssh-ed25519 "))
        assertTrue(withRightPass.publicKey.endsWith(" work"))
        assertTrue(withRightPass.fingerprint!!.startsWith("SHA256:"))
        assertTrue(withRightPass.passphraseValid)

        val withWrongPass = SshKeyPair.inspect(
            privateKey,
            passphrase = "wrong",
            comment = "work",
            verifyPassphrase = true,
        )
        assertTrue(withWrongPass != null)
        assertFalse(withWrongPass!!.passphraseValid)

        val withEmptyPass = SshKeyPair.inspect(
            privateKey,
            passphrase = "",
            comment = "work",
            verifyPassphrase = true,
        )
        assertTrue(withEmptyPass != null)
        assertFalse(withEmptyPass!!.passphraseValid)

        // Fast header-only inspection still derives the public key and fingerprint without decrypting,
        // and never claims an unverified passphrase is valid.
        val fastPreview = SshKeyPair.inspect(
            privateKey,
            passphrase = "wrong",
            comment = "work",
            verifyPassphrase = false,
        )
        assertTrue(fastPreview != null)
        assertEquals(withRightPass.publicKey, fastPreview!!.publicKey)
        assertEquals(withRightPass.fingerprint, fastPreview.fingerprint)
        assertFalse(fastPreview.passphraseValid)

        // JSch accepts the passphrase-protected key when given its passphrase.
        val jsch = com.jcraft.jsch.JSch()
        jsch.addIdentity(
            "protected",
            privateKey.toByteArray(Charsets.UTF_8),
            null,
            "correct horse".toByteArray(Charsets.UTF_8),
        )

        // Garbage text is rejected cleanly.
        assertEquals(null, SshKeyPair.inspect("not a key"))
    }

    @Test
    fun encryptedLegacyPemKeyDistinguishesLockedFromInvalid() {
        configureJsch()
        val jsch = com.jcraft.jsch.JSch()
        val pair = com.jcraft.jsch.KeyPair.genKeyPair(jsch, com.jcraft.jsch.KeyPair.RSA, 2048)
        val pemOut = java.io.ByteArrayOutputStream()
        try {
            pair.writePrivateKey(pemOut, "pem-secret".toByteArray(Charsets.UTF_8))
        } finally {
            pair.dispose()
        }
        val encryptedPem = pemOut.toString(Charsets.UTF_8.name())

        val locked = SshKeyPair.inspect(encryptedPem, passphrase = "", verifyPassphrase = true)
        assertTrue(locked != null)
        assertEquals("RSA", locked!!.algorithm)
        assertFalse(locked.passphraseValid)
        assertEquals(null, locked.publicKey)
        assertEquals(null, locked.fingerprint)

        val wrongPass = SshKeyPair.inspect(encryptedPem, passphrase = "wrong", verifyPassphrase = true)
        assertTrue(wrongPass != null)
        assertFalse(wrongPass!!.passphraseValid)
        assertEquals(null, wrongPass.publicKey)

        val unlocked = SshKeyPair.inspect(
            encryptedPem,
            passphrase = "pem-secret",
            comment = "legacy",
            verifyPassphrase = true,
        )
        assertTrue(unlocked != null)
        assertEquals("RSA", unlocked!!.algorithm)
        assertTrue(unlocked.passphraseValid)
        assertTrue(unlocked.publicKey!!.startsWith("ssh-rsa "))
        assertTrue(unlocked.publicKey.endsWith(" legacy"))
        assertTrue(unlocked.fingerprint!!.startsWith("SHA256:"))
    }

    @Test
    fun inspectSanitizesNewlinesInEmbeddedAndExplicitComments() {
        configureJsch()
        val jsch = com.jcraft.jsch.JSch()
        val pair = com.jcraft.jsch.KeyPair.genKeyPair(jsch, com.jcraft.jsch.KeyPair.ED25519)
        val out = java.io.ByteArrayOutputStream()
        try {
            pair.setPublicKeyComment("line1\r\nline2")
            pair.writeOpenSSHv1PrivateKey(out, null)
        } finally {
            pair.dispose()
        }
        val keyText = out.toString(Charsets.UTF_8.name())

        val fromEmbedded = SshKeyPair.inspect(keyText)!!
        assertFalse(fromEmbedded.publicKey!!.contains('\n'))
        assertFalse(fromEmbedded.publicKey.contains('\r'))

        val fromExplicit = SshKeyPair.inspect(keyText, comment = "a\r\nb")!!
        assertFalse(fromExplicit.publicKey!!.contains('\n'))
        assertFalse(fromExplicit.publicKey.contains('\r'))
        assertTrue(fromExplicit.publicKey.endsWith(" a  b"))
    }

    @Test
    fun keyboardInteractiveAllowsMfaWordsInHostPrefixAndRejectsMfaOrChangePrompts() {
        val hidden = booleanArrayOf(false)
        for (prompt in listOf(
            "dev@code-server's password: ",
            "(user@code-server) Password: ",
            "alice@vscode-box's password: ",
            "ops@token-host's password: ",
            "Password: ",
        )) {
            val auth = SshTunnel.Passwords(password = "s3cr3t")
            assertArrayEquals(prompt, arrayOf("s3cr3t"), auth.promptKeyboardInteractive("d", "", "", arrayOf(prompt), hidden))
            // Single-use: a second prompt round must be rejected.
            assertNull(auth.promptKeyboardInteractive("d", "", "", arrayOf(prompt), hidden))
        }

        val auth = SshTunnel.Passwords(password = "s3cr3t")
        assertArrayEquals(emptyArray<String>(), auth.promptKeyboardInteractive("d", "", "", emptyArray(), booleanArrayOf()))
        assertNull(auth.promptKeyboardInteractive("d", "", "", arrayOf("Password: "), booleanArrayOf(true)))
        assertNull(auth.promptKeyboardInteractive("d", "", "", arrayOf("Verification code: "), hidden))
        assertNull(auth.promptKeyboardInteractive("d", "", "", arrayOf("New password: "), hidden))
        assertNull(auth.promptKeyboardInteractive("d", "", "", arrayOf("Current password: "), hidden))
        assertNull(auth.promptKeyboardInteractive("d", "", "", arrayOf("OTP password: "), hidden))
        assertNull(auth.promptKeyboardInteractive("d", "Token Auth", "", arrayOf("Password: "), hidden))
        assertNull(auth.promptKeyboardInteractive("d", "", "Enter OTP", arrayOf("Password: "), hidden))
    }

    @Test
    fun httpClientReusesSharedDispatcherAndKeepsNonSpinningPool() {
        val settings = SshSettings(host = "127.0.0.1", port = 22, user = "u", credentials = SshCredentials(password = "p"))
        val shared = OkHttpClient()
        try {
            val tunnel = SshTunnel(settings, baseHttp = shared)
            val client = tunnel.http()
            assertTrue(client.dispatcher === shared.dispatcher)
            assertTrue(client.connectionPool !== shared.connectionPool)
            assertEquals(Proxy.NO_PROXY, client.proxy)

            val delegateField = client.connectionPool.javaClass.getDeclaredField("delegate").apply { isAccessible = true }
            val delegate = delegateField.get(client.connectionPool)!!
            val maxIdle = delegate.javaClass.getDeclaredField("maxIdleConnections").apply { isAccessible = true }.getInt(delegate)
            val keepAliveNs = delegate.javaClass.getDeclaredField("keepAliveDurationNs").apply { isAccessible = true }.getLong(delegate)
            assertEquals(0, maxIdle)
            assertTrue("keepAliveDurationNs must not busy-spin TaskRunner: $keepAliveNs", keepAliveNs >= TimeUnit.MINUTES.toNanos(1))

            tunnel.close()
            assertFalse(shared.dispatcher.executorService.isShutdown)
        } finally {
            shared.dispatcher.executorService.shutdown()
        }

        val standalone = SshTunnel(settings)
        val standaloneExecutor = standalone.http().dispatcher.executorService
        standalone.close()
        assertTrue(standaloneExecutor.isShutdown)
    }

    @Test
    fun x25519KeyAgreementProducesMatchingSecret() {
        val alice = X25519KeyAgreement().apply { init("X25519", 32) }
        val bob = X25519KeyAgreement().apply { init("X25519", 32) }
        assertTrue(alice.validate(bob.q))
        assertTrue(bob.validate(alice.q))
        assertFalse(alice.validate(ByteArray(31)))
        assertEquals(32, alice.q.size)
        val shared = alice.getSecret(bob.q)
        assertEquals(32, shared.size)
        assertArrayEquals(shared, bob.getSecret(alice.q))
        // Verify raw little-endian byte order against RFC 7748 / JDK XECPublicKeySpec (big-endian u).
        val aliceU = java.math.BigInteger(1, alice.q.reversedArray())
        val peerSpec = java.security.spec.XECPublicKeySpec(java.security.spec.NamedParameterSpec.X25519, aliceU)
        val peerPub = java.security.KeyFactory.getInstance("XDH").generatePublic(peerSpec)
        val bobSpki = byteArrayOf(0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x6e, 0x03, 0x21, 0x00) + bob.q
        assertArrayEquals(bobSpki, java.security.KeyFactory.getInstance("X25519").generatePublic(
            java.security.spec.X509EncodedKeySpec(bobSpki),
        ).encoded)
        assertTrue(peerPub.encoded.isNotEmpty())
        assertTrue(runCatching { X25519KeyAgreement().init("X448", 56) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { X25519KeyAgreement().init("X25519", 31) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun ed25519VerifyReturnsFalseWithoutThrowingOnMalformedLengths() {
        val gen = Ed25519KeyPairGen().apply { init("Ed25519", 32) }
        val msg = "hello".toByteArray()
        val sig = Ed25519Signature().apply {
            init()
            setPrvKey(gen.prv)
            update(msg)
        }.sign()
        fun verify(blob: ByteArray): Boolean = Ed25519Signature().apply {
            init()
            setPubKey(gen.pub)
            update(msg)
        }.verify(blob)

        assertTrue(verify(sig))
        for (bad in listOf(ByteArray(0), ByteArray(10), ByteArray(63), ByteArray(65), sshString("not-ed25519".toByteArray()) + sig)) {
            assertFalse("malformed length ${bad.size} must return false without throwing", verify(bad))
        }
    }

    private fun sshString(bytes: ByteArray): ByteArray =
        byteArrayOf(
            (bytes.size ushr 24).toByte(),
            (bytes.size ushr 16).toByte(),
            (bytes.size ushr 8).toByte(),
            bytes.size.toByte(),
        ) + bytes
}

private fun hex(text: String): ByteArray =
    text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
