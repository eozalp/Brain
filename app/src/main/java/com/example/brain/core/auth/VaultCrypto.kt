package com.example.brain.core.auth

import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

data class BrainVaultEnvelope(
    val format: String = VaultCrypto.VAULT_FORMAT,
    val kdf: String = VaultCrypto.KDF_ALGORITHM,
    val iterations: Int = VaultCrypto.PBKDF2_ITERATIONS,
    val cipher: String = VaultCrypto.CIPHER_ALGORITHM,
    val saltBase64: String,
    val ivBase64: String,
    val ciphertextBase64: String,
    val createdAt: Long = System.currentTimeMillis()
)

/**
 * End-to-end passphrase encryption for portable `.brainvault` backups (Projects + Knowledge +
 * Entity Graph + Portable AI Characters + Cross-LLM Session Checkpoints).
 *
 * Uses PBKDF2WithHmacSHA256 (120,000 iterations, 16-byte salt) -> 256-bit AES-GCM (12-byte IV,
 * 128-bit authentication tag) so backups are confidential and tamper-evident anywhere they are stored.
 */
object VaultCrypto {
    const val VAULT_FORMAT = "brain-vault-v1"
    const val KDF_ALGORITHM = "PBKDF2WithHmacSHA256"
    const val CIPHER_ALGORITHM = "AES/GCM/NoPadding"
    const val PBKDF2_ITERATIONS = 120_000
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val KEY_BITS = 256
    private const val GCM_TAG_BITS = 128
    const val MIN_PASSPHRASE_LENGTH = 8

    private val secureRandom = SecureRandom()
    private val moshi: Moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    private val envelopeAdapter = moshi.adapter(BrainVaultEnvelope::class.java).indent("  ")

    fun isEncryptedVault(raw: String): Boolean {
        val trimmed = raw.trimStart()
        return trimmed.startsWith("{") &&
            trimmed.contains("\"$VAULT_FORMAT\"") &&
            trimmed.contains("\"ciphertextBase64\"")
    }

    fun encrypt(plaintextJson: String, passphrase: String): String {
        require(passphrase.length >= MIN_PASSPHRASE_LENGTH) {
            "Passphrase must be at least $MIN_PASSPHRASE_LENGTH characters long."
        }
        val salt = ByteArray(SALT_BYTES).also { secureRandom.nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { secureRandom.nextBytes(it) }
        val key = deriveKey(passphrase, salt, PBKDF2_ITERATIONS)

        val cipher = Cipher.getInstance(CIPHER_ALGORITHM)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(VAULT_FORMAT.toByteArray(Charsets.UTF_8))
        val ciphertext = cipher.doFinal(plaintextJson.toByteArray(Charsets.UTF_8))

        val encoder = Base64.getEncoder()
        val envelope = BrainVaultEnvelope(
            saltBase64 = encoder.encodeToString(salt),
            ivBase64 = encoder.encodeToString(iv),
            ciphertextBase64 = encoder.encodeToString(ciphertext)
        )
        return envelopeAdapter.toJson(envelope)
    }

    fun decrypt(envelopeJson: String, passphrase: String): String {
        if (passphrase.isEmpty()) {
            throw SecurityException("Passphrase is required to decrypt this Brain Vault.")
        }
        val envelope = runCatching { envelopeAdapter.fromJson(envelopeJson) }.getOrNull()
            ?: throw SecurityException("Invalid encrypted Brain Vault envelope.")
        if (envelope.format != VAULT_FORMAT || envelope.iterations < 10_000 || envelope.iterations > 1_000_000) {
            throw SecurityException("Unsupported or tampered Brain Vault header.")
        }
        val decoder = Base64.getDecoder()
        val salt = runCatching { decoder.decode(envelope.saltBase64) }.getOrNull()
            ?: throw SecurityException("Malformed vault salt.")
        val iv = runCatching { decoder.decode(envelope.ivBase64) }.getOrNull()
            ?: throw SecurityException("Malformed vault IV.")
        val ciphertext = runCatching { decoder.decode(envelope.ciphertextBase64) }.getOrNull()
            ?: throw SecurityException("Malformed vault ciphertext.")

        val key = deriveKey(passphrase, salt, envelope.iterations)
        return try {
            val cipher = Cipher.getInstance(CIPHER_ALGORITHM)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(VAULT_FORMAT.toByteArray(Charsets.UTF_8))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        } catch (_: AEADBadTagException) {
            throw SecurityException("Incorrect passphrase or tampered vault file.")
        } catch (_: Exception) {
            throw SecurityException("Unable to decrypt Brain Vault — verify passphrase and file integrity.")
        }
    }

    private fun deriveKey(passphrase: String, salt: ByteArray, iterations: Int): SecretKeySpec {
        val chars = passphrase.toCharArray()
        val spec = PBEKeySpec(chars, salt, iterations, KEY_BITS)
        return try {
            val factory = SecretKeyFactory.getInstance(KDF_ALGORITHM)
            val keyBytes = factory.generateSecret(spec).encoded
            SecretKeySpec(keyBytes, "AES")
        } finally {
            spec.clearPassword()
            chars.fill('\u0000')
        }
    }
}
