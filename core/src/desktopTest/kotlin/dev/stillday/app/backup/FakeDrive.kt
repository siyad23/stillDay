package dev.stillday.app.backup

import kotlinx.serialization.json.*
import okhttp3.HttpUrl
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import java.security.MessageDigest

/**
 * Behaves like Drive v3: no ETag header, If-Match is ignored, and only the requested JSON fields are returned.
 * Requests outside the app-data scope or with parameters Drive would reject are refused.
 */
internal class FakeDrive : Dispatcher() {
    class StoredFile(val id: String, var name: String, var text: String, var properties: JsonObject) {
        var revision = 1
        var version = 1
        var trashed = false
    }
    class Call(val method: String, val url: HttpUrl, val body: String, val ifMatch: String?, val authorization: String?)

    val files = linkedMapOf<String, StoredFile>()
    val calls = mutableListOf<Call>()
    var acceptedToken = "test-token"
    /** Fields the server leaves out, as for metadata that is not available for a file. */
    var omitted = emptySet<String>()
    var corruptUploads = false
    /** Stores an update, then drops the connection partway through the response. */
    var loseUpdateResponses = false
    var pageSize = 100
    var afterDownload: (() -> Unit)? = null
    var fail: ((Call) -> MockResponse?)? = null
    val uploads get() = calls.count { it.url.encodedPath.startsWith("/upload/") }

    /** A change made by something other than the client under test. */
    @Synchronized fun edit(id: String, content: BackupContent) {
        val file = files.getValue(id)
        file.text = content.text; file.revision++; file.version++
    }

    @Synchronized override fun dispatch(request: RecordedRequest): MockResponse {
        val url = request.requestUrl!!
        val call = Call(request.method!!, url, request.body.readUtf8(), request.getHeader("If-Match"), request.getHeader("Authorization"))
        calls += call
        fail?.invoke(call)?.let { return it }
        if (call.authorization != "Bearer $acceptedToken") return error(401, "authError", "Invalid Credentials", "UNAUTHENTICATED")
        val path = url.encodedPath
        if (path.startsWith("/upload/") && url.queryParameter("uploadType") != "multipart") return error(400, "badRequest", "Bad uploadType")
        if (path == "/drive/v3/files") {
            if (url.queryParameter("spaces") != "appDataFolder") return error(403, "insufficientScopes", "Only appDataFolder is granted")
            if (url.queryParameter("q") != "trashed = false and appProperties has { key='stilldayBackup' and value='1' }")
                return error(400, "invalid", "Invalid Value")
            if (url.queryParameter("fields") != "nextPageToken,files(id,name,modifiedTime)") return error(400, "invalidParameter", "Invalid field selection")
            val start = url.queryParameter("pageToken")?.toInt() ?: 0
            val found = files.values.filter { !it.trashed && it.properties["stilldayBackup"]?.jsonPrimitive?.content == "1" }
            return json(buildJsonObject {
                putJsonArray("files") { found.drop(start).take(pageSize).forEach { file ->
                    add(JsonObject(metadata(file).filterKeys { it in setOf("id", "name", "modifiedTime") }))
                } }
                if (start + pageSize < found.size) put("nextPageToken", (start + pageSize).toString())
            })
        }
        if (url.queryParameter("fields").orEmpty().split(",").any { it.isNotEmpty() && it !in knownFields })
            return error(400, "invalidParameter", "Invalid field selection")
        if (path == "/upload/drive/v3/files" && call.method == "POST") {
            val (details, text) = parts(request, call.body)
            if (details["parents"] != JsonArray(listOf(JsonPrimitive("appDataFolder"))))
                return error(403, "insufficientParentPermissions", "Only appDataFolder is granted")
            val file = StoredFile("file-${files.size + 1}", details.getValue("name").jsonPrimitive.content, text,
                details.getValue("appProperties").jsonObject)
            files[file.id] = file
            return json(requested(url, metadata(file)))
        }
        val file = files[url.pathSegments.last()] ?: return error(404, "notFound", "File not found.", "NOT_FOUND")
        if (call.method == "PATCH") {
            val (details, text) = parts(request, call.body)
            if ("parents" in details) return error(403, "fieldNotWritable", "The parents field is not directly writable")
            file.text = if (corruptUploads) "corrupt" else text
            file.properties = JsonObject(file.properties + details.getValue("appProperties").jsonObject)
            file.revision++; file.version++
            val response = json(requested(url, metadata(file)))
            return if (loseUpdateResponses) response.setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY) else response
        }
        if (url.queryParameter("alt") == "media") {
            val response = MockResponse().setBody(file.text)
            afterDownload?.let { afterDownload = null; it() }
            return response
        }
        return json(requested(url, metadata(file)))
    }

    private fun metadata(file: StoredFile) = buildJsonObject {
        put("kind", "drive#file"); put("id", file.id); put("name", file.name); put("trashed", file.trashed)
        put("modifiedTime", "2026-11-11T12:00:00.000Z"); put("version", file.version.toString())
        put("headRevisionId", "head-${file.revision}"); put("md5Checksum", md5(file.text)); put("appProperties", file.properties)
    }

    private fun requested(url: HttpUrl, value: JsonObject): JsonObject {
        val fields = url.queryParameter("fields")?.split(",") ?: listOf("kind", "id", "name", "mimeType")
        return JsonObject(value.filterKeys { it in fields && it !in omitted })
    }

    private fun parts(request: RecordedRequest, body: String): Pair<JsonObject, String> {
        val boundary = request.getHeader("Content-Type")!!.substringAfter("boundary=").trim('"')
        val parts = body.split("--$boundary").drop(1).dropLast(1).map { it.substringAfter("\r\n\r\n").removeSuffix("\r\n") }
        return Json.parseToJsonElement(parts[0]).jsonObject to parts[1]
    }

    private fun json(value: JsonObject) = MockResponse().setHeader("Content-Type", "application/json; charset=UTF-8").setBody(value.toString())

    companion object {
        private val knownFields = setOf("kind", "id", "name", "mimeType", "modifiedTime", "headRevisionId", "md5Checksum", "version", "trashed", "appProperties")

        fun md5(text: String) = MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }

        fun error(code: Int, reason: String, message: String, status: String? = null, detail: String? = null): MockResponse =
            MockResponse().setResponseCode(code).setBody(buildJsonObject {
                putJsonObject("error") {
                    put("code", code); put("message", message)
                    putJsonArray("errors") { addJsonObject { put("message", message); put("domain", "global"); put("reason", reason) } }
                    status?.let { put("status", it) }
                    detail?.let { putJsonArray("details") { addJsonObject { put("@type", "type.googleapis.com/google.rpc.ErrorInfo"); put("reason", it) } } }
                }
            }.toString())
    }
}

internal class FakeTokens : DriveTokens {
    var current = "test-token"
    var renewed: String? = null
    val invalidated = mutableListOf<String>()
    override suspend fun token(account: String): String { check(account == "person@example.com"); return current }
    override suspend fun invalidate(token: String) { invalidated += token; renewed?.let { current = it } }
}

internal inline fun <reified T : Throwable> expectFailure(block: () -> Unit): T {
    try { block() } catch (error: Throwable) { if (error is T) return error; throw error }
    throw AssertionError("Expected ${T::class.java.simpleName}")
}

/** The version code the tested app reports to Drive. */
internal const val APP_VERSION = 33
