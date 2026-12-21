package me.leaver.rexpocket.core

import com.jcraft.jsch.JSch
import com.jcraft.jsch.KeyPair
import com.jcraft.jsch.KeyPairGenEdDSA
import com.jcraft.jsch.SignatureEdDSA
import com.jcraft.jsch.XDH
import net.i2p.crypto.eddsa.EdDSAEngine
import net.i2p.crypto.eddsa.EdDSAPrivateKey
import net.i2p.crypto.eddsa.EdDSAPublicKey
import net.i2p.crypto.eddsa.spec.EdDSANamedCurveTable
import net.i2p.crypto.eddsa.spec.EdDSAParameterSpec
import net.i2p.crypto.eddsa.spec.EdDSAPrivateKeySpec
import net.i2p.crypto.eddsa.spec.EdDSAPublicKeySpec
import java.io.ByteArrayOutputStream
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.X509EncodedKeySpec
import javax.crypto.KeyAgreement

/**
 * JCA `X25519` adapter for JSch (matching JSch's Java 11 MRJAR `com.jcraft.jsch.jce.XDH`, which
 * Android's D8/ART skips). Uses RFC 8410 SPKI (`X509EncodedKeySpec`) so it works on both Android
 * Conscrypt (API 33+, `minSdk = 35`, which rejects `NamedParameterSpec`/`XECPublicKeySpec` and
 * does not implement `XECPublicKey`) and SunEC on host JVM tests.
 */
class X25519KeyAgreement : XDH {
    private class Initialized(val publicQ: ByteArray, val agreement: KeyAgreement)

    private var state: Initialized? = null

    override fun init(name: String, keylen: Int) {
        require(name.equals("X25519", ignoreCase = true) && keylen == KEY_LEN) {
            "Unsupported XDH curve: $name ($keylen)"
        }
        val agreement = KeyAgreement.getInstance("X25519")
        val pair = KeyPairGenerator.getInstance("X25519").generateKeyPair()
        val encoded = pair.public.encoded
        check(encoded.size == SPKI_PREFIX.size + KEY_LEN && hasSpkiPrefix(encoded)) {
            "Unexpected X25519 SPKI encoding (${encoded.size} bytes)"
        }
        val q = encoded.copyOfRange(SPKI_PREFIX.size, encoded.size)
        agreement.init(pair.private)
        state = Initialized(q, agreement)
    }

    override fun getQ(): ByteArray = checkNotNull(state) { "X25519KeyAgreement not initialized" }.publicQ

    override fun getSecret(Q: ByteArray): ByteArray {
        val agreement = checkNotNull(state) { "X25519KeyAgreement not initialized" }.agreement
        val peerKey = KeyFactory.getInstance("X25519")
            .generatePublic(X509EncodedKeySpec(SPKI_PREFIX + Q))
        agreement.doPhase(peerKey, true)
        return agreement.generateSecret()
    }

    override fun validate(u: ByteArray): Boolean = u.size == KEY_LEN

    private companion object {
        private const val KEY_LEN = 32
        // RFC 8410 SubjectPublicKeyInfo header for id-X25519 (OID 1.3.101.110), 32-byte BIT STRING.
        private val SPKI_PREFIX = byteArrayOf(
            0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x6e, 0x03, 0x21, 0x00,
        )

        private fun hasSpkiPrefix(encoded: ByteArray): Boolean {
            for (i in SPKI_PREFIX.indices) if (encoded[i] != SPKI_PREFIX[i]) return false
            return true
        }
    }
}

/**
 * Ed25519 for JSch on Android: JSch's own Java 15 MRJAR classes are ignored by D8/ART, and JCA
 * has no raw 32-byte seed-to-public-key derivation API required by `keypairgen_fromprivate.eddsa`.
 * The signature is RFC 8032 over the pure-Java eddsa library that ships with the app.
 */
class Ed25519Signature : SignatureEdDSA {
    private val params: EdDSAParameterSpec = EdDSANamedCurveTable.getByName(EdDSANamedCurveTable.ED_25519)
    private val message = ByteArrayOutputStream()
    private var engine: EdDSAEngine? = null

    override fun init() {
        engine = EdDSAEngine(MessageDigest.getInstance(params.hashAlgorithm)).apply {
            setParameter(EdDSAEngine.ONE_SHOT_MODE)
        }
        message.reset()
    }

    override fun setPubKey(y: ByteArray) {
        val engine = engine ?: fresh()
        message.reset()
        engine.initVerify(EdDSAPublicKey(EdDSAPublicKeySpec(y, params)))
    }

    override fun setPrvKey(bytes: ByteArray) {
        val engine = engine ?: fresh()
        message.reset()
        engine.initSign(EdDSAPrivateKey(EdDSAPrivateKeySpec(bytes, params)))
    }

    override fun update(foo: ByteArray) {
        message.write(foo)
    }

    override fun sign(): ByteArray {
        val engine = engine ?: fresh()
        val data = message.toByteArray()
        message.reset()
        return engine.signOneShot(data)
    }

    override fun verify(sig: ByteArray): Boolean {
        val engine = engine ?: fresh()
        val data = message.toByteArray()
        message.reset()
        // SSH wraps a signature in two strings: its algorithm's name, then the raw signature.
        // JSch also calls this with a bare 64-byte signature, so only a well-formed name is unwrapped.
        var raw = sig
        val nameLength = if (raw.size >= 4) {
            ((raw[0].toInt() and 0xff) shl 24) or ((raw[1].toInt() and 0xff) shl 16) or
                ((raw[2].toInt() and 0xff) shl 8) or (raw[3].toInt() and 0xff)
        } else {
            -1
        }
        if (nameLength in 1..raw.size - 4) {
            val name = String(raw, 4, nameLength, Charsets.UTF_8)
            if (name == "ssh-ed25519") {
                val lengthAt = 4 + nameLength
                if (lengthAt + 4 > raw.size) return false
                val length = ((raw[lengthAt].toInt() and 0xff) shl 24) or
                    ((raw[lengthAt + 1].toInt() and 0xff) shl 16) or
                    ((raw[lengthAt + 2].toInt() and 0xff) shl 8) or
                    (raw[lengthAt + 3].toInt() and 0xff)
                val start = lengthAt + 4
                if (length < 0 || start + length != raw.size) return false
                raw = raw.copyOfRange(start, start + length)
            }
        }
        if (raw.size != 64) return false
        return engine.verifyOneShot(data, raw)
    }

    private fun fresh(): EdDSAEngine {
        init()
        return engine!!
    }
}

/** The key half of [Ed25519Signature]: JSch derives a public key from an OpenSSH private key here. */
class Ed25519KeyPairGen : KeyPairGenEdDSA {
    private val params: EdDSAParameterSpec = EdDSANamedCurveTable.getByName(EdDSANamedCurveTable.ED_25519)
    private var key: EdDSAPrivateKey? = null

    override fun init(name: String, keylen: Int) {
        require(name == "Ed25519") { "Unsupported curve $name" }
        val seed = ByteArray(32)
        SecureRandom().nextBytes(seed)
        derive(seed)
    }

    override fun init(name: String, prv: ByteArray) {
        require(name == "Ed25519") { "Unsupported curve $name" }
        derive(prv)
    }

    override fun getPub(): ByteArray = key?.abyte ?: throw IllegalStateException("No Ed25519 key")

    override fun getPrv(): ByteArray = key?.seed ?: throw IllegalStateException("No Ed25519 key")

    private fun derive(seed: ByteArray) {
        key = EdDSAPrivateKey(EdDSAPrivateKeySpec(seed, params))
    }
}

/** Public metadata derived from an OpenSSH or PEM private key without persisting duplicates. */
data class SshKeySummary(
    /** OpenSSH authorized_keys line, or null for an encrypted legacy PEM/PKCS#8 key not yet unlocked. */
    val publicKey: String?,
    /** `SHA256:...` fingerprint, or null when [publicKey] cannot be read before decryption. */
    val fingerprint: String?,
    val algorithm: String,
    val passphraseValid: Boolean,
)

/**
 * Generates Ed25519 keys on-device and inspects existing OpenSSH/PEM private keys using JSch's
 * configured Android-compatible Ed25519 implementation.
 */
object SshKeyPair {
    fun generateEd25519(): String {
        configureJsch()
        val pair = KeyPair.genKeyPair(JSch(), KeyPair.ED25519)
        try {
            val privateOut = ByteArrayOutputStream()
            pair.writeOpenSSHv1PrivateKey(privateOut, null)
            return privateOut.toString(Charsets.UTF_8.name())
        } finally {
            pair.dispose()
        }
    }

    /**
     * Parses [privateKey] and derives its OpenSSH public key line and SHA-256 fingerprint.
     *
     * OpenSSH v1 keys store the public key unencrypted in their header, so leaving
     * [verifyPassphrase] false avoids running the expensive bcrypt KDF during UI rendering (in
     * which case [SshKeySummary.passphraseValid] stays false for encrypted keys until verified).
     * Legacy encrypted PEM/PKCS#8 keys hide their public key until decrypted: when recognised but
     * still locked, this returns a summary with `passphraseValid = false`, and
     * null [SshKeySummary.publicKey]/[SshKeySummary.fingerprint]. Returns null only when the input
     * is not a recognisable private key.
     */
    fun inspect(
        privateKey: String,
        passphrase: String = "",
        comment: String = "",
        verifyPassphrase: Boolean = false,
    ): SshKeySummary? {
        if (privateKey.isBlank()) return null
        configureJsch()
        val jsch = JSch()
        val keyBytes = privateKey.toByteArray(Charsets.UTF_8)
        val passBytes = passphrase.takeIf { it.isNotEmpty() }?.toByteArray(Charsets.UTF_8)
        var pair: KeyPair? = null
        return try {
            pair = KeyPair.load(jsch, keyBytes, null)
            val encrypted = pair.isEncrypted
            val needsDecrypt = encrypted && (verifyPassphrase || pair.publicKeyBlob == null)
            val passphraseValid = when {
                !encrypted -> true
                !needsDecrypt -> false
                passBytes != null -> pair.decrypt(passBytes)
                else -> false
            }
            val blob = pair.publicKeyBlob
            if (blob == null) {
                if (!encrypted) return null
                return SshKeySummary(
                    publicKey = null,
                    fingerprint = null,
                    algorithm = algorithmName(pair),
                    passphraseValid = false,
                )
            }
            val publicOut = ByteArrayOutputStream()
            val effectiveComment = comment.ifBlank { pair.publicKeyComment.orEmpty() }
                .replace('\r', ' ')
                .replace('\n', ' ')
                .trim()
            pair.writePublicKey(publicOut, effectiveComment)
            SshKeySummary(
                publicKey = publicOut.toString(Charsets.UTF_8.name()).trim(),
                fingerprint = SshFingerprint.of(blob),
                algorithm = algorithmName(pair),
                passphraseValid = passphraseValid,
            )
        } catch (_: Exception) {
            null
        } finally {
            keyBytes.fill(0)
            passBytes?.fill(0)
            pair?.dispose()
        }
    }

    private fun algorithmName(pair: KeyPair): String = when (pair.keyType) {
        KeyPair.ED25519 -> "Ed25519"
        KeyPair.ECDSA -> "ECDSA"
        KeyPair.RSA -> "RSA"
        KeyPair.DSA -> "DSA"
        else -> pair.keyTypeString?.takeIf { it.isNotBlank() } ?: "SSH"
    }
}
