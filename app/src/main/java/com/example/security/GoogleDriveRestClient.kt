package com.example.security

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/**
 * Google Drive REST v3 client storing encrypted backups in private appDataFolder
 * (with optional Drive appProperties metadata so backups can be listed & inspected pre-download).
 */
data class DriveBackupMetadata(
    val fileId: String,
    val name: String,
    val modifiedTimeMillis: Long,
    val sizeBytes: Long,
    val isEncrypted: Boolean = false,
    val customerCount: Int = 0,
    val transactionCount: Int = 0,
    val expenseCount: Int = 0,
    val imageCount: Int = 0,
    val appVersionName: String = "",
    val maskedEmail: String = "",
    val emailHash: String = ""
)

sealed class DriveCloudError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class Offline : DriveCloudError("No internet connection. Please connect and retry.")
    class Unauthorized : DriveCloudError("Google Drive session expired. Please sign in again.")
    class StorageQuotaExceeded : DriveCloudError("Google Drive storage is full. Free up space on Drive and retry.")
    class WrongAccount(val backupMaskedEmail: String) :
        DriveCloudError("Backup belongs to a different Google account ($backupMaskedEmail).")
    class NotFound : DriveCloudError("Backup file not found on Google Drive.")
    class NetworkInterrupted(detail: String) : DriveCloudError("Network interrupted ($detail). Existing data unchanged.")
    class ServerError(val code: Int, detail: String) : DriveCloudError("Google Drive error ($code): $detail")
}

interface DriveCloudTransport {
    suspend fun testConnection(accessToken: String): Result<String>
    suspend fun listBackups(accessToken: String): Result<List<DriveBackupMetadata>>
    suspend fun uploadBackup(
        accessToken: String,
        fileName: String,
        sourceFile: File,
        metadataProps: Map<String, String>
    ): Result<DriveBackupMetadata>
    suspend fun downloadBackupToFile(
        accessToken: String,
        fileId: String,
        destFile: File
    ): Result<File>
    suspend fun deleteFile(accessToken: String, fileId: String): Result<Unit>
}

class OkHttpGoogleDriveTransport(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(45, TimeUnit.SECONDS)
        .build()
) : DriveCloudTransport {

    companion object {
        private const val DRIVE_FILES_URL = "https://www.googleapis.com/drive/v3/files"
        private const val DRIVE_UPLOAD_URL = "https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable"
        private const val DRIVE_ABOUT_URL = "https://www.googleapis.com/drive/v3/about?fields=user(emailAddress,displayName),storageQuota(limit,usage)"
    }

    override suspend fun testConnection(accessToken: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url(DRIVE_ABOUT_URL)
                .header("Authorization", "Bearer $accessToken")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(mapHttpError(resp.code, bodyStr))
                }
                val json = JSONObject(bodyStr)
                val email = json.optJSONObject("user")?.optString("emailAddress").orEmpty()
                Result.success(email.ifBlank { "Connected" })
            }
        } catch (e: Exception) {
            Result.failure(mapNetworkException(e))
        }
    }

    override suspend fun listBackups(accessToken: String): Result<List<DriveBackupMetadata>> = withContext(Dispatchers.IO) {
        try {
            val url = "$DRIVE_FILES_URL?spaces=appDataFolder" +
                "&orderBy=modifiedTime%20desc" +
                "&pageSize=50" +
                "&fields=files(id,name,modifiedTime,size,appProperties)"
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $accessToken")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(mapHttpError(resp.code, bodyStr))
                }
                val root = JSONObject(bodyStr)
                val files: JSONArray = root.optJSONArray("files") ?: JSONArray()
                val out = ArrayList<DriveBackupMetadata>(files.length())
                for (i in 0 until files.length()) {
                    val obj = files.getJSONObject(i)
                    val props = obj.optJSONObject("appProperties")
                    out.add(
                        DriveBackupMetadata(
                            fileId = obj.getString("id"),
                            name = obj.optString("name", "backup.json"),
                            modifiedTimeMillis = parseIsoTime(obj.optString("modifiedTime", "")),
                            sizeBytes = obj.optString("size", "0").toLongOrNull() ?: 0L,
                            isEncrypted = props?.optString("encrypted") == "true",
                            customerCount = props?.optString("customers")?.toIntOrNull() ?: 0,
                            transactionCount = props?.optString("transactions")?.toIntOrNull() ?: 0,
                            expenseCount = props?.optString("expenses")?.toIntOrNull() ?: 0,
                            imageCount = props?.optString("images")?.toIntOrNull() ?: 0,
                            appVersionName = props?.optString("app_version").orEmpty(),
                            maskedEmail = props?.optString("masked_email").orEmpty(),
                            emailHash = props?.optString("email_hash").orEmpty()
                        )
                    )
                }
                Result.success(out)
            }
        } catch (e: Exception) {
            Result.failure(mapNetworkException(e))
        }
    }

    override suspend fun uploadBackup(
        accessToken: String,
        fileName: String,
        sourceFile: File,
        metadataProps: Map<String, String>
    ): Result<DriveBackupMetadata> = withContext(Dispatchers.IO) {
        try {
            if (!sourceFile.exists() || sourceFile.length() == 0L) {
                return@withContext Result.failure(IllegalArgumentException("Backup source file is empty or missing"))
            }

            val propsJson = JSONObject()
            metadataProps.forEach { (k, v) -> propsJson.put(k, v.take(120)) }

            val metaJson = JSONObject().apply {
                put("name", fileName)
                put("parents", JSONArray().put("appDataFolder"))
                put("appProperties", propsJson)
            }

            val startReq = Request.Builder()
                .url("$DRIVE_UPLOAD_URL&fields=id,name,modifiedTime,size,appProperties")
                .header("Authorization", "Bearer $accessToken")
                .header("X-Upload-Content-Type", "application/octet-stream")
                .header("X-Upload-Content-Length", sourceFile.length().toString())
                .post(metaJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            val sessionUri = client.newCall(startReq).execute().use { startResp ->
                val errBody = if (!startResp.isSuccessful) startResp.body?.string().orEmpty() else ""
                if (!startResp.isSuccessful) {
                    return@withContext Result.failure(mapHttpError(startResp.code, errBody))
                }
                startResp.header("Location")
                    ?: return@withContext Result.failure(DriveCloudError.ServerError(500, "Missing resumable upload URL"))
            }

            val streamBody = object : RequestBody() {
                override fun contentType() = "application/octet-stream".toMediaType()
                override fun contentLength(): Long = sourceFile.length()
                override fun writeTo(sink: BufferedSink) {
                    val buf = ByteArray(64 * 1024)
                    FileInputStream(sourceFile).use { fis ->
                        while (true) {
                            val read = fis.read(buf)
                            if (read <= 0) break
                            sink.write(buf, 0, read)
                        }
                    }
                }
            }

            val putReq = Request.Builder()
                .url(sessionUri)
                .header("Authorization", "Bearer $accessToken")
                .put(streamBody)
                .build()

            client.newCall(putReq).execute().use { putResp ->
                val respStr = putResp.body?.string().orEmpty()
                if (!putResp.isSuccessful) {
                    return@withContext Result.failure(mapHttpError(putResp.code, respStr))
                }
                val obj = JSONObject(respStr)
                val uploadedSize = obj.optString("size", sourceFile.length().toString()).toLongOrNull() ?: sourceFile.length()
                if (uploadedSize != sourceFile.length()) {
                    return@withContext Result.failure(DriveCloudError.NetworkInterrupted("Upload size mismatch"))
                }
                Result.success(
                    DriveBackupMetadata(
                        fileId = obj.getString("id"),
                        name = obj.optString("name", fileName),
                        modifiedTimeMillis = parseIsoTime(obj.optString("modifiedTime", "")),
                        sizeBytes = uploadedSize,
                        isEncrypted = metadataProps["encrypted"] == "true",
                        customerCount = metadataProps["customers"]?.toIntOrNull() ?: 0,
                        transactionCount = metadataProps["transactions"]?.toIntOrNull() ?: 0,
                        expenseCount = metadataProps["expenses"]?.toIntOrNull() ?: 0,
                        imageCount = metadataProps["images"]?.toIntOrNull() ?: 0,
                        appVersionName = metadataProps["app_version"].orEmpty(),
                        maskedEmail = metadataProps["masked_email"].orEmpty(),
                        emailHash = metadataProps["email_hash"].orEmpty()
                    )
                )
            }
        } catch (e: Exception) {
            Result.failure(mapNetworkException(e))
        }
    }

    override suspend fun downloadBackupToFile(
        accessToken: String,
        fileId: String,
        destFile: File
    ): Result<File> = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url("$DRIVE_FILES_URL/$fileId?alt=media")
                .header("Authorization", "Bearer $accessToken")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val err = resp.body?.string().orEmpty()
                    return@withContext Result.failure(mapHttpError(resp.code, err))
                }
                val body = resp.body ?: return@withContext Result.failure(DriveCloudError.NetworkInterrupted("Empty download body"))
                val expectedLen = body.contentLength()
                var totalRead = 0L
                destFile.parentFile?.mkdirs()
                body.byteStream().use { input ->
                    FileOutputStream(destFile).use { output ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                            totalRead += n
                        }
                    }
                }
                if (expectedLen > 0L && totalRead != expectedLen) {
                    destFile.delete()
                    return@withContext Result.failure(DriveCloudError.NetworkInterrupted("Truncated download"))
                }
                Result.success(destFile)
            }
        } catch (e: Exception) {
            destFile.delete()
            Result.failure(mapNetworkException(e))
        }
    }

    override suspend fun deleteFile(accessToken: String, fileId: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url("$DRIVE_FILES_URL/$fileId")
                .header("Authorization", "Bearer $accessToken")
                .delete()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful && resp.code != 404) {
                    val err = resp.body?.string().orEmpty()
                    return@withContext Result.failure(mapHttpError(resp.code, err))
                }
                Result.success(Unit)
            }
        } catch (e: Exception) {
            Result.failure(mapNetworkException(e))
        }
    }

    private fun mapHttpError(code: Int, body: String): DriveCloudError {
        return when {
            code == 401 -> DriveCloudError.Unauthorized()
            code == 404 -> DriveCloudError.NotFound()
            code == 403 && (body.contains("storageQuotaExceeded", ignoreCase = true) ||
                body.contains("quotaExceeded", ignoreCase = true)) -> DriveCloudError.StorageQuotaExceeded()
            else -> DriveCloudError.ServerError(code, body.take(180))
        }
    }

    private fun mapNetworkException(e: Exception): DriveCloudError {
        return when (e) {
            is DriveCloudError -> e
            is UnknownHostException -> DriveCloudError.Offline()
            is SocketTimeoutException -> DriveCloudError.NetworkInterrupted("Connection timed out")
            is IOException -> DriveCloudError.NetworkInterrupted(e.message ?: "I/O error")
            else -> DriveCloudError.ServerError(0, e.message ?: "Unexpected error")
        }
    }

    private fun parseIsoTime(iso: String): Long {
        if (iso.isBlank()) return 0L
        val patterns = listOf("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", "yyyy-MM-dd'T'HH:mm:ss'Z'")
        for (p in patterns) {
            try {
                val fmt = SimpleDateFormat(p, Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
                val parsed = fmt.parse(iso)
                if (parsed != null) return parsed.time
            } catch (_: Exception) {
            }
        }
        return 0L
    }
}

object GoogleDriveCloudClient {

    @Volatile
    var transport: DriveCloudTransport = OkHttpGoogleDriveTransport()

    private const val MAX_CLOUD_BACKUPS = 7

    suspend fun testConnection(context: Context): Result<String> {
        val token = GoogleIdentityManager.getFreshDriveAccessToken(context)
            ?: return Result.failure(DriveCloudError.Unauthorized())
        return transport.testConnection(token)
    }

    suspend fun listCloudBackups(context: Context): Result<List<DriveBackupMetadata>> {
        val token = GoogleIdentityManager.getFreshDriveAccessToken(context)
            ?: return Result.failure(DriveCloudError.Unauthorized())
        return transport.listBackups(token)
    }

    suspend fun uploadVerifiedBackupAndPrune(
        context: Context,
        fileName: String,
        sourceFile: File,
        metadataProps: Map<String, String>
    ): Result<DriveBackupMetadata> {
        val token = GoogleIdentityManager.getFreshDriveAccessToken(context)
            ?: return Result.failure(DriveCloudError.Unauthorized())

        val uploadResult = transport.uploadBackup(token, fileName, sourceFile, metadataProps)
        if (uploadResult.isFailure) return uploadResult

        // Prune older cloud backups strictly AFTER upload verification succeeds
        val listRes = transport.listBackups(token)
        val existing = listRes.getOrNull().orEmpty()
        if (existing.size > MAX_CLOUD_BACKUPS) {
            existing.drop(MAX_CLOUD_BACKUPS).forEach { old ->
                transport.deleteFile(token, old.fileId)
            }
        }
        return uploadResult
    }

    suspend fun downloadCloudBackupToFile(
        context: Context,
        fileId: String,
        destFile: File
    ): Result<File> {
        val token = GoogleIdentityManager.getFreshDriveAccessToken(context)
            ?: return Result.failure(DriveCloudError.Unauthorized())
        return transport.downloadBackupToFile(token, fileId, destFile)
    }

    suspend fun deleteAllCloudBackups(context: Context): Result<Int> {
        val token = GoogleIdentityManager.getFreshDriveAccessToken(context)
            ?: return Result.failure(DriveCloudError.Unauthorized())
        val listRes = transport.listBackups(token)
        val list = listRes.getOrElse { return Result.failure(it) }
        var deleted = 0
        for (item in list) {
            if (transport.deleteFile(token, item.fileId).isSuccess) {
                deleted++
            }
        }
        return Result.success(deleted)
    }
}
