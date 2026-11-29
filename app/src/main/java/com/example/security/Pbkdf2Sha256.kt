package com.example.security

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Arrays
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Pure-Kotlin PBKDF2-HMAC-SHA256 key derivation compatible with Android API 24+
 * (since SecretKeyFactory "PBKDF2WithHmacSHA256" is only available on API 26+).
 */
object Pbkdf2Sha256 {

    const val DEFAULT_ITERATIONS = 310_000
    const val KEY_LENGTH_BYTES = 32
    const val SALT_LENGTH_BYTES = 16

    fun generateSalt(lengthBytes: Int = SALT_LENGTH_BYTES): ByteArray {
        val salt = ByteArray(lengthBytes)
        SecureRandom().nextBytes(salt)
        return salt
    }

    fun deriveKey(
        passwordChars: CharArray,
        salt: ByteArray,
        iterations: Int = DEFAULT_ITERATIONS,
        keyLengthBytes: Int = KEY_LENGTH_BYTES
    ): ByteArray {
        require(iterations > 0) { "iterations must be positive" }
        require(keyLengthBytes > 0) { "keyLengthBytes must be positive" }

        val passwordBytes = charsToUtf8Bytes(passwordChars)
        val mac = Mac.getInstance("HmacSHA256")
        val keySpec = SecretKeySpec(passwordBytes, "HmacSHA256")
        mac.init(keySpec)

        val hashLen = mac.macLength // 32
        val blockCount = (keyLengthBytes + hashLen - 1) / hashLen
        val output = ByteArray(keyLengthBytes)
        val intBlock = ByteArray(4)
        var offset = 0

        try {
            val u = ByteArray(hashLen)
            val t = ByteArray(hashLen)
            for (blockIndex in 1..blockCount) {
                intBlock[0] = (blockIndex ushr 24).toByte()
                intBlock[1] = (blockIndex ushr 16).toByte()
                intBlock[2] = (blockIndex ushr 8).toByte()
                intBlock[3] = blockIndex.toByte()

                mac.reset()
                mac.update(salt)
                mac.update(intBlock)
                var current = mac.doFinal()
                System.arraycopy(current, 0, t, 0, hashLen)

                for (iter in 2..iterations) {
                    mac.reset()
                    mac.update(current)
                    current = mac.doFinal()
                    System.arraycopy(current, 0, u, 0, hashLen)
                    for (j in 0 until hashLen) {
                        t[j] = (t[j].toInt() xor u[j].toInt()).toByte()
                    }
                }

                val copyLen = minOf(hashLen, keyLengthBytes - offset)
                System.arraycopy(t, 0, output, offset, copyLen)
                offset += copyLen
            }
            zeroize(u, t)
        } finally {
            zeroize(passwordBytes, intBlock)
        }
        return output
    }

    fun sha256(bytes: ByteArray): ByteArray {
        return MessageDigest.getInstance("SHA-256").digest(bytes)
    }

    fun sha256Hex(text: String): String {
        val digest = sha256(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
        return MessageDigest.isEqual(a, b)
    }

    fun zeroize(vararg arrays: ByteArray?) {
        for (arr in arrays) {
            if (arr != null) Arrays.fill(arr, 0.toByte())
        }
    }

    fun zeroizeChars(vararg arrays: CharArray?) {
        for (arr in arrays) {
            if (arr != null) Arrays.fill(arr, '\u0000')
        }
    }

    private fun charsToUtf8Bytes(chars: CharArray): ByteArray {
        val charBuf = CharBuffer.wrap(chars)
        val byteBuf: ByteBuffer = Charsets.UTF_8.encode(charBuf)
        val bytes = ByteArray(byteBuf.remaining())
        byteBuf.get(bytes)
        if (byteBuf.hasArray()) {
            Arrays.fill(byteBuf.array(), 0.toByte())
        }
        return bytes
    }
}
