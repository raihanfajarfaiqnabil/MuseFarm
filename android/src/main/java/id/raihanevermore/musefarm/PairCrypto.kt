package id.raihanevermore.musefarm

import java.math.BigInteger
import java.security.*
import java.security.interfaces.ECPublicKey
import java.security.spec.*
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Enkripsi login lewat QR. Harus sejalan dengan cloud/src/pair.rs. */
internal object PairCrypto {
    private const val INFO = "musefarm-pair-v1"
    private val header = "3059301306072a8648ce3d020106082a8648ce3d030107034200"
        .chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val decoder = Base64.getUrlDecoder()

    private fun random(size: Int) = ByteArray(size).also(SecureRandom()::nextBytes)

    fun newId() = random(16).joinToString("") { "%02x".format(it) }

    fun newKeys(): KeyPair = KeyPairGenerator.getInstance("EC")
        .apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    fun privateKey(scalar: BigInteger): PrivateKey {
        val curve = (newKeys().public as ECPublicKey).params
        return KeyFactory.getInstance("EC").generatePrivate(ECPrivateKeySpec(scalar, curve))
    }

    /** Titik tak terkompresi, 65 byte. */
    private fun point(key: PublicKey) = key.encoded.let { it.copyOfRange(it.size - 65, it.size) }

    private fun publicKey(point: ByteArray) =
        KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(header + point))

    fun publicText(key: PublicKey): String = encoder.encodeToString(point(key))

    fun code(id: String, public: String): String {
        val hash = MessageDigest.getInstance("SHA-256").digest("$id.$public".toByteArray())
        val number = BigInteger(1, hash.copyOfRange(0, 4)).toLong()
        return "%06d".format(number % 1_000_000)
    }

    private fun hmac(key: ByteArray, data: ByteArray) =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)

    private fun cipher(mode: Int, private: PrivateKey, public: PublicKey, id: String, nonce: ByteArray): Cipher {
        val shared = KeyAgreement.getInstance("ECDH").run { init(private); doPhase(public, true); generateSecret() }
        val key = hmac(hmac(id.toByteArray(), shared), INFO.toByteArray() + 1.toByte())
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            updateAAD(id.toByteArray())
        }
    }

    fun seal(id: String, recipient: String, data: ByteArray): String {
        val sender = newKeys()
        val nonce = random(12)
        val sealed = cipher(Cipher.ENCRYPT_MODE, sender.private, publicKey(decoder.decode(recipient)), id, nonce)
            .doFinal(data)
        return encoder.encodeToString(point(sender.public) + nonce + sealed)
    }

    /** `null` bila bukan untuk kunci ini atau sudah diubah. */
    fun open(id: String, private: PrivateKey, box: String): ByteArray? = runCatching {
        val bytes = decoder.decode(box)
        cipher(Cipher.DECRYPT_MODE, private, publicKey(bytes.copyOfRange(0, 65)), id, bytes.copyOfRange(65, 77))
            .doFinal(bytes.copyOfRange(77, bytes.size))
    }.getOrNull()
}
