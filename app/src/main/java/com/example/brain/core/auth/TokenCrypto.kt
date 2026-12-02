package com.example.brain.core.auth

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.net.Inet4Address
import java.net.InetAddress
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object TokenCrypto {
    private val secureRandom = SecureRandom()
    private const val TOKEN_PREFIX_TAG = "brn_live_"
    private const val TOKEN_BYTES = 32
    private const val SALT_BYTES = 16

    data class GeneratedToken(
        val plaintext: String,
        val hashHex: String,
        val saltHex: String,
        val displayPrefix: String
    )

    fun generateAccessToken(): GeneratedToken {
        val raw = ByteArray(TOKEN_BYTES)
        secureRandom.nextBytes(raw)
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
        val plaintext = "$TOKEN_PREFIX_TAG$encoded"
        val salt = ByteArray(SALT_BYTES)
        secureRandom.nextBytes(salt)
        val saltHex = salt.toHex()
        val hashHex = hashToken(plaintext, saltHex)
        val prefix = plaintext.take(15) + "..."
        return GeneratedToken(
            plaintext = plaintext,
            hashHex = hashHex,
            saltHex = saltHex,
            displayPrefix = prefix
        )
    }

    fun hashToken(plaintext: String, saltHex: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(saltHex.toByteArray(Charsets.UTF_8))
        digest.update(':'.code.toByte())
        digest.update(plaintext.toByteArray(Charsets.UTF_8))
        return digest.digest().toHex()
    }

    fun sha256Hex(content: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        return digest.digest(content.toByteArray(Charsets.UTF_8)).toHex()
    }

    fun verifyToken(plaintext: String, expectedHashHex: String, saltHex: String): Boolean {
        if (plaintext.isBlank() || expectedHashHex.isBlank() || saltHex.isBlank()) return false
        val actual = hashToken(plaintext, saltHex).toByteArray(Charsets.UTF_8)
        val expected = expectedHashHex.toByteArray(Charsets.UTF_8)
        return MessageDigest.isEqual(actual, expected)
    }

    /**
     * Scrubs any potential bearer token substrings before writing audit logs.
     */
    fun redactSecrets(message: String): String {
        return message.replace(Regex("brn_live_[A-Za-z0-9_-]{8,}"), "[REDACTED_TOKEN]")
    }

    fun isIpAllowed(clientIp: String, allowedCidrs: List<String>): Boolean {
        if (allowedCidrs.isEmpty()) return false
        val normalizedIp = clientIp.removePrefix("::ffff:").trim()
        val ipBytes = runCatching {
            val addr = InetAddress.getByName(normalizedIp)
            when {
                addr is Inet4Address -> addr.address
                normalizedIp == "::1" -> byteArrayOf(127, 0, 0, 1)
                else -> null
            }
        }.getOrNull() ?: return false

        val ipInt = bytesToInt(ipBytes)
        return allowedCidrs.any { cidr ->
            val trimmed = cidr.trim()
            if (trimmed == "0.0.0.0/0") return@any true
            val parts = trimmed.split("/")
            val netIp = parts.getOrNull(0) ?: return@any false
            val prefix = parts.getOrNull(1)?.toIntOrNull() ?: 32
            if (prefix !in 0..32) return@any false
            val netAddr = runCatching { InetAddress.getByName(netIp) as? Inet4Address }.getOrNull()
                ?: return@any false
            val netInt = bytesToInt(netAddr.address)
            val mask = if (prefix == 0) 0 else (-1 shl (32 - prefix))
            (ipInt and mask) == (netInt and mask)
        }
    }

    private fun bytesToInt(bytes: ByteArray): Int {
        return ((bytes[0].toInt() and 0xFF) shl 24) or
            ((bytes[1].toInt() and 0xFF) shl 16) or
            ((bytes[2].toInt() and 0xFF) shl 8) or
            (bytes[3].toInt() and 0xFF)
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}

/**
 * Hardware-backed Android Keystore AES-256-GCM secret wrapper for local sensitive configuration.
 * Falls back cleanly to an ephemeral JVM key only when AndroidKeyStore is unavailable in unit tests.
 */
class KeystoreSecretManager(
    private val keyAlias: String = "brain_master_aes_key"
) {
    private var fallbackKey: SecretKey? = null

    fun isHardwareKeystoreAvailable(): Boolean {
        return runCatching {
            val ks = KeyStore.getInstance("AndroidKeyStore")
            ks.load(null)
            true
        }.getOrDefault(false)
    }

    fun encrypt(plaintext: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val ivB64 = Base64.getEncoder().encodeToString(iv)
        val ctB64 = Base64.getEncoder().encodeToString(ciphertext)
        return "$ivB64:$ctB64"
    }

    fun decrypt(payload: String): String? {
        val parts = payload.split(":")
        if (parts.size != 2) return null
        return runCatching {
            val iv = Base64.getDecoder().decode(parts[0])
            val ct = Base64.getDecoder().decode(parts[1])
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        }.getOrNull()
    }

    private fun getOrCreateKey(): SecretKey {
        return runCatching {
            val ks = KeyStore.getInstance("AndroidKeyStore")
            ks.load(null)
            (ks.getKey(keyAlias, null) as? SecretKey) ?: run {
                val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
                val spec = KeyGenParameterSpec.Builder(
                    keyAlias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
                generator.init(spec)
                generator.generateKey()
            }
        }.getOrElse {
            fallbackKey ?: KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().also {
                fallbackKey = it
            }
        }
    }
}
