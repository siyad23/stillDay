package dev.stillday.app.backup

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

interface DriveTokens {
    suspend fun token(account: String): String
    suspend fun invalidate(token: String)
}

/** [appVersion] is this app's version code. It is stored with each upload so older versions refuse newer backups. */
open class DriveApi(private val tokens: DriveTokens, private val appVersion: Int, private val client: OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(20, TimeUnit.SECONDS).readTimeout(45, TimeUnit.SECONDS).writeTimeout(45, TimeUnit.SECONDS)
    .followRedirects(false).build(), private val baseUrl: String = "https://www.googleapis.com/") : BackupRemoteStore {
    private val json = Json { ignoreUnknownKeys = true }
    private val type = "application/json; charset=utf-8".toMediaType()
    private val fields = "id,name,modifiedTime,headRevisionId,md5Checksum,version,trashed,appProperties"
    private data class Metadata(val revision: String, val md5: String?)

    suspend fun list(account: String): List<DriveFile> {
        val files = mutableListOf<DriveFile>()
        var page: String? = null
        do {
            val url = (baseUrl + "drive/v3/files").toHttpUrlBuilder()
                .addQueryParameter("spaces", "appDataFolder")
                .addQueryParameter("q", "trashed = false and appProperties has { key='stilldayBackup' and value='1' }")
                .addQueryParameter("fields", "nextPageToken,files(id,name,modifiedTime)")
                .addQueryParameter("pageSize", "100").addQueryParameter("orderBy", "modifiedTime desc")
            page?.let { url.addQueryParameter("pageToken", it) }
            val body = json.parseToJsonElement(request(account, Request.Builder().url(url.build()).get().build(), 1_000_000)).jsonObject
            files += body["files"]?.jsonArray.orEmpty().map { file(it.jsonObject) }
            require(files.size <= 1000) { "Too many Drive backups. Remove unused backups before reconnecting." }
            page = body["nextPageToken"]?.jsonPrimitive?.contentOrNull
        } while (page != null)
        return files
    }

    suspend fun create(account: String, name: String, content: BackupContent): DriveFile {
        val metadata = buildJsonObject {
            put("name", name); put("mimeType", "application/json")
            putJsonArray("parents") { add("appDataFolder") }
            putJsonObject("appProperties") { put("stilldayBackup", "1"); put("stilldayVersion", appVersion.toString()) }
        }
        val url = (baseUrl + "upload/drive/v3/files").toHttpUrlBuilder().addQueryParameter("uploadType", "multipart")
            .addQueryParameter("fields", fields).build()
        val body = multipart(metadata.toString(), content.text)
        val value = json.parseToJsonElement(request(account, Request.Builder().url(url).post(body).build(), 32_768)).jsonObject
        confirmUpload(value, content)
        return file(value).copy(revision = requireNotNull(revision(value)) {
            "Drive saved the new backup without a revision, so it was not connected. Try restoring it from Google Drive."
        })
    }

    override suspend fun read(account: String, fileId: String): RemoteBackup {
        repeat(3) {
            val before = metadata(account, fileId)
            val url = (baseUrl + "drive/v3/files/" + fileId).toHttpUrlBuilder().addQueryParameter("alt", "media").build()
            val response = request(account, Request.Builder().url(url).get().build(), BackupContent.MAX_BYTES)
            val after = metadata(account, fileId)
            if (before.revision == after.revision) {
                before.md5?.let { expected ->
                    require(md5(response).equals(expected, true)) { "Drive backup changed during download. Try syncing again." }
                }
                return RemoteBackup(BackupContent.parse(response), after.revision)
            }
        }
        throw DriveConflictException()
    }

    override suspend fun unchanged(account: String, fileId: String, revision: String): Boolean = metadata(account, fileId).revision == revision

    /**
     * Drive v3 has no conditional update, so the revision is compared before uploading. This is not atomic: a write from
     * another device is overwritten if it lands after the check and before Drive commits this upload, which includes the
     * whole transfer. That version then exists only on the other device until it syncs and keeps a local safety copy.
     */
    override suspend fun write(account: String, fileId: String, expectedRevision: String, content: BackupContent): RemoteBackup {
        require(expectedRevision.isNotBlank()) { "The Drive backup revision is unknown. Backup was not overwritten." }
        if (metadata(account, fileId).revision != expectedRevision) throw DriveConflictException()
        val url = (baseUrl + "upload/drive/v3/files/" + fileId).toHttpUrlBuilder().addQueryParameter("uploadType", "multipart")
            .addQueryParameter("fields", fields).build()
        val metadata = buildJsonObject { putJsonObject("appProperties") { put("stilldayBackup", "1"); put("stilldayVersion", appVersion.toString()) } }
        val value = json.parseToJsonElement(request(account, Request.Builder().url(url)
            .patch(multipart(metadata.toString(), content.text)).build(), 32_768)).jsonObject
        confirmUpload(value, content)
        return RemoteBackup(content, requireNotNull(revision(value)) { "Drive did not supply a revision for the uploaded backup. Sync will check it again." })
    }

    private suspend fun metadata(account: String, id: String): Metadata {
        require(Regex("[A-Za-z0-9_-]+").matches(id)) { "Invalid Drive backup ID." }
        val url = (baseUrl + "drive/v3/files/" + id).toHttpUrlBuilder().addQueryParameter("fields", fields).build()
        val value = json.parseToJsonElement(request(account, Request.Builder().url(url).get().build(), 32_768)).jsonObject
        val writerVersion = value["appProperties"]?.jsonObject?.get("stilldayVersion")?.jsonPrimitive?.intOrNull
        require(writerVersion == null || writerVersion <= appVersion) { "This backup was saved by a newer Stillday version. Update the app before syncing." }
        require(value["trashed"]?.jsonPrimitive?.booleanOrNull != true) { "The Drive backup is in the trash. Restore it or create a new backup." }
        val revision = requireNotNull(revision(value)) { "Drive did not supply a backup revision. Sync paused to protect your data." }
        return Metadata(revision, value.text("md5Checksum"))
    }

    /**
     * Opaque token for the stored content. Drive v3 sends no ETag. `version` also moves for server-side changes that
     * nobody made, so it is used only when both content fields are missing.
     */
    private fun revision(value: JsonObject): String? {
        val head = value.text("headRevisionId"); val md5 = value.text("md5Checksum")
        return if (head != null || md5 != null) "rev:${head.orEmpty()}:${md5.orEmpty()}" else value.text("version")?.let { "version:$it" }
    }

    private fun confirmUpload(value: JsonObject, content: BackupContent) {
        val stored = value.text("md5Checksum") ?: return
        if (!md5(content.text).equals(stored, true)) throw IOException("Drive did not confirm the uploaded backup. Sync will check it again.")
    }

    private fun md5(text: String): String = MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    private fun file(value: JsonObject) = DriveFile(value.getValue("id").jsonPrimitive.content,
        value.getValue("name").jsonPrimitive.content, value["modifiedTime"]?.jsonPrimitive?.contentOrNull.orEmpty())

    private fun multipart(metadata: String, content: String): RequestBody = MultipartBody.Builder().setType("multipart/related".toMediaType())
        .addPart(metadata.toRequestBody(type)).addPart(content.toRequestBody(type)).build()

    private fun String.toHttpUrlBuilder(): HttpUrl.Builder = toHttpUrl().newBuilder()

    /** Google Play services can return a cached token that has expired. Replace it once before asking the user to reconnect. */
    private suspend fun request(account: String, request: Request, limit: Int): String {
        repeat(2) {
            val token = tokens.token(account)
            send(request, token, limit)?.let { return it }
            tokens.invalidate(token)
        }
        throw DriveAuthException()
    }

    /** Null means Google rejected the access token. */
    private suspend fun send(request: Request, token: String, limit: Int): String? = withContext(Dispatchers.IO) {
        client.newCall(request.newBuilder().header("Authorization", "Bearer $token").header("Accept", "application/json").build()).execute().use { response ->
            if (response.code == 401) return@withContext null
            if (!response.isSuccessful) {
                val error = failure(response, token)
                if (error is DriveAuthException) tokens.invalidate(token)
                throw error
            }
            val body = response.body ?: throw IOException("Drive returned an empty response.")
            require(body.contentLength() <= limit) { "Drive response exceeds the backup size limit." }
            val output = java.io.ByteArrayOutputStream()
            body.byteStream().use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer); if (count < 0) break
                    require(output.size() + count <= limit) { "Drive response exceeds the backup size limit." }
                    output.write(buffer, 0, count)
                }
            }
            output.toString("UTF-8")
        }
    }

    private fun failure(response: Response, token: String): Exception {
        // The body is optional detail. An unreadable or non-JSON one still reports the HTTP status.
        val error = runCatching { json.parseToJsonElement(response.peekBody(16_384).string()).jsonObject["error"] as? JsonObject }.getOrNull()
        val reasons = listOf("errors", "details").flatMap { (error?.get(it) as? JsonArray).orEmpty() }
            .mapNotNull { (it as? JsonObject)?.text("reason") } + listOfNotNull(error?.text("status"))
        fun has(vararg names: String) = names.any { it in reasons }
        return when {
            has("accessNotConfigured", "SERVICE_DISABLED") ->
                IOException("The Google Drive API is not enabled for this app's Google Cloud project. Enable it there, wait a few minutes, then sync again.")
            has("insufficientPermissions", "ACCESS_TOKEN_SCOPE_INSUFFICIENT") ->
                DriveAuthException("Stillday does not have permission to use its Drive backup folder. Reconnect Google Drive and allow access.")
            has("storageQuotaExceeded") ->
                IOException("Your Google account storage is full. Free some space, then sync again. Your changes are saved on this device.")
            has("domainPolicy") -> IOException("Your organization does not allow Stillday to use Google Drive. Choose another account.")
            response.code == 429 || has("rateLimitExceeded", "userRateLimitExceeded", "dailyLimitExceeded", "quotaExceeded",
                "RATE_LIMIT_EXCEEDED", "RESOURCE_EXHAUSTED") -> IOException("Google Drive is busy. Automatic backup will retry.")
            response.code == 404 -> IOException("Drive backup was not found. Reconnect the original account or create a new backup.")
            else -> {
                val reason = reasons.firstOrNull()?.let { " ($it)" }.orEmpty()
                val detail = error?.text("message")?.let { " ${it.take(200)}" }.orEmpty()
                val advice = if (response.code == 403) "Google Drive denied access$reason." else "Google Drive returned HTTP ${response.code}$reason. Automatic backup will retry."
                IOException((advice + detail).replace(token, "[hidden]"))
            }
        }
    }
}
