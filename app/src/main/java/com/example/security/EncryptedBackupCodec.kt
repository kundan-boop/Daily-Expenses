package com.example.security

import android.util.Base64
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Streaming AES-256-GCM chunked backup codec with O(1) memory footprint.
 * Format:
 *   Line 1: LEDGER_ENC_V1\n
 *   Line 2: <Authenticated Header JSON>\n
 *   Binary frames:
 *     - DATA frame: [0x01][4-byte plaintextLen][12-byte IV][ciphertext + 16-byte GCM tag]
 *     - EOF frame:  [0x00][4-byte len=40][12-byte IV][enc(totalBytes[8] + sha256[32]) + 16-byte GCM tag]
 */
object EncryptedBackupCodec {

    const val MAGIC_HEADER = "LEDGER_ENC_V1"
    const val CHUNK_SIZE_BYTES = 64 * 1024
    private const val FRAME_DATA: Byte = 0x01
    private const val FRAME_EOF: Byte = 0x00
    private const val GCM_IV_LEN = 12
    private const val GCM_TAG_BITS = 128

    sealed class DecryptionFailure(message: String, cause: Throwable? = null) : Exception(message, cause) {
        class WrongCredentials : DecryptionFailure("Incorrect passphrase or recovery code.")
        class AccountMismatch(val expectedMaskedEmail: String, val actualMaskedEmail: String) :
            DecryptionFailure("This backup belongs to Google account $expectedMaskedEmail, not $actualMaskedEmail.")
        class CorruptedOrTruncated(detail: String) :
            DecryptionFailure("Backup file is corrupted or incomplete ($detail).")
        class UnsupportedFormat(detail: String) :
            DecryptionFailure("Unsupported encrypted backup format ($detail).")
    }

    data class BackupEnvelopeHeader(
        val formatVersion: Int = 1,
        val alg: String = "AES-256-GCM-CHUNKED",
        val chunkSize: Int = CHUNK_SIZE_BYTES,
        val kdf: String = "PBKDF2-HMAC-SHA256",
        val iterations: Int = Pbkdf2Sha256.DEFAULT_ITERATIONS,
        val saltPassphraseB64: String,
        val wrappedDekByPassphraseB64: String,
        val saltRecoveryB64: String,
        val wrappedDekByRecoveryB64: String,
        val accountEmailHash: String = "",
        val maskedEmail: String = "",
        val appVersionName: String = "",
        val appVersionCode: Long = 0L,
        val createdAt: Long = System.currentTimeMillis(),
        val customerCount: Int = 0,
        val transactionCount: Int = 0,
        val expenseCount: Int = 0,
        val imageCount: Int = 0,
        val totalBalance: Double = 0.0
    ) {
        fun toJson(): JSONObject {
            return JSONObject().apply {
                put("formatVersion", formatVersion)
                put("alg", alg)
                put("chunkSize", chunkSize)
                put("kdf", kdf)
                put("iterations", iterations)
                put("saltPassphraseB64", saltPassphraseB64)
                put("wrappedDekByPassphraseB64", wrappedDekByPassphraseB64)
                put("saltRecoveryB64", saltRecoveryB64)
                put("wrappedDekByRecoveryB64", wrappedDekByRecoveryB64)
                put("accountEmailHash", accountEmailHash)
                put("maskedEmail", maskedEmail)
                put("appVersionName", appVersionName)
                put("appVersionCode", appVersionCode)
                put("createdAt", createdAt)
                put("customerCount", customerCount)
                put("transactionCount", transactionCount)
                put("expenseCount", expenseCount)
                put("imageCount", imageCount)
                put("totalBalance", totalBalance)
            }
        }

        companion object {
            fun fromJson(json: JSONObject): BackupEnvelopeHeader {
                return BackupEnvelopeHeader(
                    formatVersion = json.optInt("formatVersion", 1),
                    alg = json.optString("alg", "AES-256-GCM-CHUNKED"),
                    chunkSize = json.optInt("chunkSize", CHUNK_SIZE_BYTES),
                    kdf = json.optString("kdf", "PBKDF2-HMAC-SHA256"),
                    iterations = json.optInt("iterations", Pbkdf2Sha256.DEFAULT_ITERATIONS),
                    saltPassphraseB64 = json.optString("saltPassphraseB64", ""),
                    wrappedDekByPassphraseB64 = json.optString("wrappedDekByPassphraseB64", ""),
                    saltRecoveryB64 = json.optString("saltRecoveryB64", ""),
                    wrappedDekByRecoveryB64 = json.optString("wrappedDekByRecoveryB64", ""),
                    accountEmailHash = json.optString("accountEmailHash", ""),
                    maskedEmail = json.optString("maskedEmail", ""),
                    appVersionName = json.optString("appVersionName", ""),
                    appVersionCode = json.optLong("appVersionCode", 0L),
                    createdAt = json.optLong("createdAt", 0L),
                    customerCount = json.optInt("customerCount", 0),
                    transactionCount = json.optInt("transactionCount", 0),
                    expenseCount = json.optInt("expenseCount", 0),
                    imageCount = json.optInt("imageCount", 0),
                    totalBalance = json.optDouble("totalBalance", 0.0)
                )
            }
        }
    }

    data class BackupInspection(
        val isEncrypted: Boolean,
        val header: BackupEnvelopeHeader? = null
    )

    data class DecryptionOutcome(
        val header: BackupEnvelopeHeader,
        val dekBytes: ByteArray,
        val totalPlaintextBytes: Long
    )

    enum class UnlockMode {
        PASSPHRASE,
        RECOVERY_CODE
    }

    fun inspectStream(bufferedInput: BufferedInputStream): BackupInspection {
        bufferedInput.mark(64)
        val probe = ByteArray(MAGIC_HEADER.length + 1)
        var read = 0
        while (read < probe.size) {
            val n = bufferedInput.read(probe, read, probe.size - read)
            if (n <= 0) break
            read += n
        }
        val isEnc = read >= MAGIC_HEADER.length &&
            String(probe, 0, MAGIC_HEADER.length, Charsets.UTF_8) == MAGIC_HEADER &&
            (read == MAGIC_HEADER.length || probe[MAGIC_HEADER.length] == '\n'.code.toByte())
        bufferedInput.reset()
        if (!isEnc) return BackupInspection(isEncrypted = false)

        val line1 = readLineUtf8(bufferedInput)
        if (line1 != MAGIC_HEADER) return BackupInspection(isEncrypted = false)
        val headerLine = readLineUtf8(bufferedInput) ?: throw DecryptionFailure.CorruptedOrTruncated("Missing header")
        val header = try {
            BackupEnvelopeHeader.fromJson(JSONObject(headerLine))
        } catch (e: Exception) {
            throw DecryptionFailure.CorruptedOrTruncated("Malformed header")
        }
        return BackupInspection(isEncrypted = true, header = header)
    }

    /**
     * Streams plaintext input to encrypted output using chunked AES-256-GCM.
     * Note: Caller is responsible for providing or zeroizing DEK; this zeroes working buffers.
     */
    fun encryptStream(
        plaintextInput: InputStream,
        encryptedOutput: OutputStream,
        header: BackupEnvelopeHeader,
        dekBytes: ByteArray
    ): Long {
        require(dekBytes.size == 32) { "DEK must be 256 bits" }
        val bos = BufferedOutputStream(encryptedOutput, CHUNK_SIZE_BYTES)
        bos.write("$MAGIC_HEADER\n".toByteArray(Charsets.UTF_8))
        bos.write("${header.toJson()}\n".toByteArray(Charsets.UTF_8))

        val dos = DataOutputStream(bos)
        val keySpec = SecretKeySpec(dekBytes, "AES")
        val rng = SecureRandom()
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(header.chunkSize.coerceIn(4096, 256 * 1024))

        var chunkIndex = 0L
        var totalBytes = 0L

        while (true) {
            val n = readFullyUpTo(plaintextInput, buffer)
            if (n <= 0) break

            digest.update(buffer, 0, n)
            totalBytes += n

            val iv = ByteArray(GCM_IV_LEN).also { rng.nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD("LEDGER_ENC_V1|DATA|$chunkIndex|${header.createdAt}".toByteArray(Charsets.UTF_8))
            val encrypted = cipher.doFinal(buffer, 0, n)

            dos.writeByte(FRAME_DATA.toInt())
            dos.writeInt(n)
            dos.write(iv)
            dos.write(encrypted)
            chunkIndex++
        }

        // Write authenticated EOF integrity frame containing total length + SHA-256 digest
        val eofPayload = ByteBuffer.allocate(40)
            .putLong(totalBytes)
            .put(digest.digest())
            .array()
        val eofIv = ByteArray(GCM_IV_LEN).also { rng.nextBytes(it) }
        val eofCipher = Cipher.getInstance("AES/GCM/NoPadding")
        eofCipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, eofIv))
        eofCipher.updateAAD("LEDGER_ENC_V1|EOF|$chunkIndex|${header.createdAt}".toByteArray(Charsets.UTF_8))
        val encryptedEof = eofCipher.doFinal(eofPayload)

        dos.writeByte(FRAME_EOF.toInt())
        dos.writeInt(eofPayload.size)
        dos.write(eofIv)
        dos.write(encryptedEof)
        dos.flush()

        Pbkdf2Sha256.zeroize(buffer, eofPayload)
        return totalBytes
    }

    /**
     * Unwraps the DEK from the backup envelope header using either Passphrase or 24-char Recovery Code,
     * then verifies and decrypts the entire chunked AES-256-GCM stream + final SHA-256 integrity frame.
     */
    fun decryptStream(
        encryptedInput: InputStream,
        plaintextOutput: OutputStream,
        secret: String,
        unlockMode: UnlockMode,
        expectedAccountEmailHash: String? = null,
        allowAccountMismatch: Boolean = false
    ): DecryptionOutcome {
        val bis = encryptedInput as? BufferedInputStream ?: BufferedInputStream(encryptedInput, CHUNK_SIZE_BYTES)
        val line1 = readLineUtf8(bis) ?: throw DecryptionFailure.CorruptedOrTruncated("Empty stream")
        if (line1 != MAGIC_HEADER) {
            throw DecryptionFailure.UnsupportedFormat("Missing $MAGIC_HEADER prefix")
        }
        val headerLine = readLineUtf8(bis) ?: throw DecryptionFailure.CorruptedOrTruncated("Missing header")
        val header = try {
            BackupEnvelopeHeader.fromJson(JSONObject(headerLine))
        } catch (e: Exception) {
            throw DecryptionFailure.CorruptedOrTruncated("Invalid header JSON")
        }

        if (header.formatVersion != 1) {
            throw DecryptionFailure.UnsupportedFormat("formatVersion=${header.formatVersion}")
        }

        if (!allowAccountMismatch &&
            !expectedAccountEmailHash.isNullOrBlank() &&
            header.accountEmailHash.isNotBlank() &&
            !header.accountEmailHash.equals(expectedAccountEmailHash, ignoreCase = true)
        ) {
            throw DecryptionFailure.AccountMismatch(
                expectedMaskedEmail = header.maskedEmail.ifBlank { "another Google account" },
                actualMaskedEmail = "current account"
            )
        }

        val dek = unwrapDekForSecret(header, secret, unlockMode)
            ?: throw DecryptionFailure.WrongCredentials()

        val dis = DataInputStream(bis)
        val keySpec = SecretKeySpec(dek, "AES")
        val digest = MessageDigest.getInstance("SHA-256")
        var chunkIndex = 0L
        var totalDecodedBytes = 0L
        var sawEof = false

        val bos = BufferedOutputStream(plaintextOutput, CHUNK_SIZE_BYTES)
        try {
            while (!sawEof) {
                val frameTypeInt = dis.read()
                if (frameTypeInt == -1) {
                    throw DecryptionFailure.CorruptedOrTruncated("Unexpected end of stream before EOF frame")
                }
                val frameType = frameTypeInt.toByte()
                val plaintextLen = dis.readInt()
                if (plaintextLen < 0 || plaintextLen > 1024 * 1024) {
                    throw DecryptionFailure.CorruptedOrTruncated("Invalid frame size $plaintextLen")
                }
                val iv = ByteArray(GCM_IV_LEN)
                dis.readFully(iv)
                val encLen = plaintextLen + 16 // 128-bit GCM tag
                val ciphertext = ByteArray(encLen)
                dis.readFully(ciphertext)

                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, iv))

                when (frameType) {
                    FRAME_DATA -> {
                        cipher.updateAAD("LEDGER_ENC_V1|DATA|$chunkIndex|${header.createdAt}".toByteArray(Charsets.UTF_8))
                        val plain = try {
                            cipher.doFinal(ciphertext)
                        } catch (e: Exception) {
                            throw DecryptionFailure.CorruptedOrTruncated("Chunk $chunkIndex authentication failed")
                        }
                        if (plain.size != plaintextLen) {
                            throw DecryptionFailure.CorruptedOrTruncated("Chunk size mismatch")
                        }
                        digest.update(plain)
                        bos.write(plain)
                        totalDecodedBytes += plain.size
                        chunkIndex++
                    }
                    FRAME_EOF -> {
                        if (plaintextLen != 40) {
                            throw DecryptionFailure.CorruptedOrTruncated("Invalid EOF payload length")
                        }
                        cipher.updateAAD("LEDGER_ENC_V1|EOF|$chunkIndex|${header.createdAt}".toByteArray(Charsets.UTF_8))
                        val eofPlain = try {
                            cipher.doFinal(ciphertext)
                        } catch (e: Exception) {
                            throw DecryptionFailure.CorruptedOrTruncated("EOF authentication failed")
                        }
                        val buf = ByteBuffer.wrap(eofPlain)
                        val expectedLen = buf.long
                        val expectedSha = ByteArray(32)
                        buf.get(expectedSha)
                        val actualSha = digest.digest()
                        if (expectedLen != totalDecodedBytes || !Pbkdf2Sha256.constantTimeEquals(actualSha, expectedSha)) {
                            throw DecryptionFailure.CorruptedOrTruncated("SHA-256 checksum mismatch")
                        }
                        sawEof = true
                    }
                    else -> throw DecryptionFailure.CorruptedOrTruncated("Unknown frame type $frameType")
                }
            }
            bos.flush()
        } catch (e: EOFException) {
            throw DecryptionFailure.CorruptedOrTruncated("Truncated frame data")
        }

        return DecryptionOutcome(
            header = header,
            dekBytes = dek,
            totalPlaintextBytes = totalDecodedBytes
        )
    }

    fun unwrapDekForSecret(
        header: BackupEnvelopeHeader,
        secret: String,
        unlockMode: UnlockMode
    ): ByteArray? {
        val (saltB64, wrappedB64, aad, chars) = when (unlockMode) {
            UnlockMode.PASSPHRASE -> Quad(
                header.saltPassphraseB64,
                header.wrappedDekByPassphraseB64,
                "DEK_WRAP_PASSPHRASE_V1",
                secret.toCharArray()
            )
            UnlockMode.RECOVERY_CODE -> Quad(
                header.saltRecoveryB64,
                header.wrappedDekByRecoveryB64,
                "DEK_WRAP_RECOVERY_V1",
                SecurityVault.normalizeRecoveryCode(secret).toCharArray()
            )
        }
        if (saltB64.isBlank() || wrappedB64.isBlank() || chars.isEmpty()) {
            Pbkdf2Sha256.zeroizeChars(chars)
            return null
        }
        val salt = Base64.decode(saltB64, Base64.NO_WRAP)
        var kek: ByteArray? = null
        return try {
            kek = Pbkdf2Sha256.deriveKey(chars, salt, header.iterations.coerceAtLeast(1000))
            SecurityVault.unwrapWithRawAesGcm(kek, wrappedB64, aad.toByteArray(Charsets.UTF_8))
        } finally {
            Pbkdf2Sha256.zeroizeChars(chars)
            Pbkdf2Sha256.zeroize(kek)
        }
    }

    private data class Quad(
        val saltB64: String,
        val wrappedB64: String,
        val aad: String,
        val chars: CharArray
    )

    private fun readFullyUpTo(input: InputStream, buffer: ByteArray): Int {
        var total = 0
        while (total < buffer.size) {
            val n = input.read(buffer, total, buffer.size - total)
            if (n <= 0) break
            total += n
        }
        return total
    }

    private fun readLineUtf8(input: InputStream): String? {
        val bytes = java.io.ByteArrayOutputStream()
        var b = input.read()
        if (b == -1) return null
        while (b != -1 && b != '\n'.code) {
            bytes.write(b)
            b = input.read()
        }
        return bytes.toString("UTF-8").trimEnd('\r')
    }
}
