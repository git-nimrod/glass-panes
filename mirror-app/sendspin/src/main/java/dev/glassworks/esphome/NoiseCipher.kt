package dev.glassworks.esphome

import com.southernstorm.noise.protocol.CipherState
import com.southernstorm.noise.protocol.Noise

/*
 * Written for Glass Panes (MIT), in place of Glassworks' `esphome-api` Noise.kt, which the Sendspin player imports these two
 * names from. Glassworks' version runs on Bouncy Castle; this one runs on noise-java (`org.signal.forks:noise-java`), which the
 * app already carries for its own ESPHome server (EspNoise.kt), so the app needs no Bouncy Castle (about 8 MB). Same behaviour:
 * the Sendspin unit tests (SsCryptoTest, SsMessagesTest) run against this file.
 */

/** Thrown when a Noise message fails AEAD authentication: a wrong key, or tampering. */
public class NoiseMacException : Exception("Handshake MAC failure")

/**
 * Noise `CipherState` with ChaChaPoly (Noise spec §5.1): 96-bit nonce = 32 zero bits followed by the 64-bit little-endian
 * counter, which counts up with each message, so messages must be handled in order. A message that fails to decrypt does not
 * use up a nonce. One instance per direction of a session. Not thread-safe.
 *
 * @param key The 32-byte cipher key from the handshake.
 */
public class NoiseCipher(key: ByteArray) {
    private val cipher: CipherState = Noise.createCipher("ChaChaPoly").also {
        require(key.size == 32) { "a ChaChaPoly key is 32 bytes" }
        it.initializeKey(key, 0)
    }

    /** Encrypts [plaintext] with associated data [ad]; returns the ciphertext with its 16-byte tag. */
    public fun encrypt(ad: ByteArray, plaintext: ByteArray): ByteArray {
        val out = ByteArray(plaintext.size + TAG)
        val n = cipher.encryptWithAd(ad, plaintext, 0, out, 0, plaintext.size)
        return if (n == out.size) out else out.copyOf(n)
    }

    /** Decrypts [ciphertext] with associated data [ad]. Throws [NoiseMacException] if it doesn't authenticate. */
    public fun decrypt(ad: ByteArray, ciphertext: ByteArray): ByteArray {
        if (ciphertext.size < TAG) throw NoiseMacException()
        val out = ByteArray(ciphertext.size - TAG)
        val n = try {
            cipher.decryptWithAd(ad, ciphertext, 0, out, 0, ciphertext.size)
        } catch (e: javax.crypto.BadPaddingException) {
            throw NoiseMacException()
        }
        return if (n == out.size) out else out.copyOf(n)
    }

    private companion object {
        const val TAG = 16
    }
}
