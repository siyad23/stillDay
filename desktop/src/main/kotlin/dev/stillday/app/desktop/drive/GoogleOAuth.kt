package dev.stillday.app.desktop.drive

import dev.stillday.app.backup.DriveAuthException
import dev.stillday.app.ops.OpsAuthException
import dev.stillday.app.ops.SHEETS_SCOPE
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit

/** The Desktop OAuth client from Google Cloud. Blank values mean Drive is not configured in this build. */
data class OAuthClient(val clientId: String, val clientSecret: String,
    val authorizeUrl: String = "https://accounts.google.com/o/oauth2/v2/auth",
    val tokenUrl: String = "https://oauth2.googleapis.com/token") {
    val configured get() = clientId.isNotBlank() && clientSecret.isNotBlank()
}

const val DRIVE_SCOPE = "https://www.googleapis.com/auth/drive.appdata"

/**
 * What a sign-in is for: the scope it asks for (with openid and email) and its errors, worded for the feature and of the
 * feature's exception type, so each caller knows when to ask the user to connect again.
 */
class OAuthPurpose(val scope: String, val feature: String, val deniedMessage: String, val missingScopeMessage: String,
    val reconnectMessage: String, val authError: (String) -> Exception) {
    companion object {
        val DRIVE = OAuthPurpose(DRIVE_SCOPE, "Google Drive", "Google Drive access was not granted.",
            "Stillday needs access to its Drive app folder. Connect again and allow it.",
            "Reconnect Google Drive to continue automatic backups.", ::DriveAuthException)
        val SHEETS = OAuthPurpose(SHEETS_SCOPE, "Google Sheets", "Google Sheets access was not granted.",
            "Stillday needs permission to edit your spreadsheets. Connect again and allow it.",
            "Connect Google Sheets again to keep Ops in sync.", ::OpsAuthException)
    }
}

/** Proof Key for Code Exchange (RFC 7636) with the S256 method. */
object Pkce {
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    fun verifier(random: SecureRandom = SecureRandom()): String = encoder.encodeToString(ByteArray(32).also(random::nextBytes))
    fun challenge(verifier: String): String = encoder.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
    fun state(random: SecureRandom = SecureRandom()): String = encoder.encodeToString(ByteArray(24).also(random::nextBytes))
}

/** What arrived at the loopback address. */
sealed interface Callback {
    data class Code(val code: String) : Callback
    data class Failure(val message: String) : Callback
    /** Not the redirect (for example the browser asking for /favicon.ico). */
    data object Other : Callback
}

object LoopbackCallback {
    /** Reads an HTTP request line such as `GET /?state=…&code=… HTTP/1.1`. A wrong or missing state is refused. */
    fun parse(requestLine: String, expectedState: String, deniedMessage: String = OAuthPurpose.DRIVE.deniedMessage): Callback {
        val parts = requestLine.trim().split(' ')
        if (parts.size < 2 || parts[0] != "GET") return Callback.Other
        val target = parts[1]
        if (target.substringBefore('?') != "/") return Callback.Other
        val query = target.substringAfter('?', "").split('&').filter { it.isNotEmpty() }.associate { pair ->
            URLDecoder.decode(pair.substringBefore('='), Charsets.UTF_8) to URLDecoder.decode(pair.substringAfter('=', ""), Charsets.UTF_8)
        }
        if (query["state"] != expectedState) return Callback.Failure("The sign-in response did not match this request. Try connecting again.")
        query["error"]?.let { error ->
            return Callback.Failure(if (error == "access_denied") deniedMessage else "Google sign-in failed ($error).")
        }
        return query["code"]?.takeIf { it.isNotBlank() }?.let { Callback.Code(it) } ?: Callback.Failure("Google did not return a sign-in code.")
    }
}

/** The result of signing in: the account and its long-lived refresh token, plus a first access token. */
data class TokenGrant(val account: String, val refreshToken: String, val accessToken: String, val expiresAtMillis: Long)
data class AccessToken(val token: String, val expiresAtMillis: Long)

/**
 * Google's installed-app flow: the system browser opens Google's consent page, which returns to a one-time listener on
 * 127.0.0.1 with a random port. PKCE and a random state bind the response to this request.
 */
class GoogleOAuth(private val client: OAuthClient, private val http: OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(20, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build(),
    private val openBrowser: (URI) -> Unit = ::browse, private val now: () -> Long = System::currentTimeMillis) {
    private val json = Json { ignoreUnknownKeys = true }

    fun authorizationUrl(redirectUri: String, challenge: String, state: String, loginHint: String?, purpose: OAuthPurpose = OAuthPurpose.DRIVE): String {
        val params = linkedMapOf("client_id" to client.clientId, "redirect_uri" to redirectUri, "response_type" to "code",
            "scope" to "${purpose.scope} openid email", "code_challenge" to challenge, "code_challenge_method" to "S256", "state" to state,
            "access_type" to "offline", "prompt" to "consent")
        loginHint?.let { params["login_hint"] = it }
        return client.authorizeUrl + "?" + params.entries.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, Charsets.UTF_8)}" }
    }

    /** Opens the browser and waits up to [timeoutMillis] for the user to finish granting [purpose]'s scope. */
    suspend fun signIn(loginHint: String? = null, timeoutMillis: Int = 5 * 60_000, purpose: OAuthPurpose = OAuthPurpose.DRIVE): TokenGrant {
        check(client.configured) { "${purpose.feature} is not configured in this build." }
        val verifier = Pkce.verifier()
        val state = Pkce.state()
        val code = ServerSocket().use { server ->
            server.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
            // Short accept timeouts let a cancelled sign-in (window closed, user gave up) release the port promptly.
            server.soTimeout = 500
            val redirect = "http://127.0.0.1:${server.localPort}/"
            openBrowser(URI(authorizationUrl(redirect, Pkce.challenge(verifier), state, loginHint, purpose)))
            redirect to awaitCode(server, state, now() + timeoutMillis, purpose)
        }
        return exchange(code.second, code.first, verifier, purpose)
    }

    private suspend fun awaitCode(server: ServerSocket, state: String, deadline: Long, purpose: OAuthPurpose): String = withContext(Dispatchers.IO) {
        while (true) {
            ensureActive()
            if (now() > deadline) throw IOException("Google sign-in timed out. Try connecting again.")
            val socket = try { server.accept() } catch (_: SocketTimeoutException) { continue }
            socket.use {
                it.soTimeout = 10_000
                val line = runCatching { it.getInputStream().bufferedReader().readLine() }.getOrNull().orEmpty()
                val result = LoopbackCallback.parse(line, state, purpose.deniedMessage)
                val (status, text) = when (result) {
                    is Callback.Code -> "200 OK" to "Stillday is connected. You can close this tab and return to Stillday."
                    is Callback.Failure -> "400 Bad Request" to result.message
                    Callback.Other -> "404 Not Found" to ""
                }
                val body = "<!doctype html><meta charset=utf-8><title>Stillday</title><body style=\"font-family:sans-serif;margin:3em\"><p>$text</p>"
                val bytes = body.toByteArray(Charsets.UTF_8)
                it.getOutputStream().write(("HTTP/1.1 $status\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\n" +
                    "Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII) + bytes)
                it.getOutputStream().flush()
                when (result) {
                    is Callback.Code -> return@withContext result.code
                    is Callback.Failure -> throw IOException(result.message)
                    Callback.Other -> Unit
                }
            }
        }
        @Suppress("UNREACHABLE_CODE")
        error("unreachable")
    }

    private suspend fun exchange(code: String, redirect: String, verifier: String, purpose: OAuthPurpose): TokenGrant {
        val body = post(FormBody.Builder().add("code", code).add("client_id", client.clientId).add("client_secret", client.clientSecret)
            .add("redirect_uri", redirect).add("grant_type", "authorization_code").add("code_verifier", verifier).build(), purpose)
        val scopes = body.text("scope").orEmpty().split(' ')
        // Google lets the user untick a scope on the consent page.
        if (purpose.scope !in scopes) throw purpose.authError(purpose.missingScopeMessage)
        val refresh = body.text("refresh_token") ?: throw IOException("Google did not return a lasting sign-in. Connect again.")
        val account = body.text("id_token")?.let(::emailFromIdToken) ?: throw IOException("Google did not share the account email. Connect again.")
        return TokenGrant(account, refresh, body.text("access_token") ?: throw IOException("Google did not return an access token."), expiry(body))
    }

    /**
     * A new access token for a stored refresh token. A revoked or expired grant asks the user to reconnect, with
     * [purpose]'s exception type (DriveAuthException for Drive, OpsAuthException for Sheets).
     */
    suspend fun refresh(refreshToken: String, purpose: OAuthPurpose = OAuthPurpose.DRIVE): AccessToken {
        val body = post(FormBody.Builder().add("client_id", client.clientId).add("client_secret", client.clientSecret)
            .add("refresh_token", refreshToken).add("grant_type", "refresh_token").build(), purpose)
        return AccessToken(body.text("access_token") ?: throw IOException("Google did not return an access token."), expiry(body))
    }

    private fun expiry(body: JsonObject) = now() + ((body["expires_in"] as? JsonPrimitive)?.longOrNull ?: 3600) * 1000

    private suspend fun post(form: FormBody, purpose: OAuthPurpose): JsonObject = withContext(Dispatchers.IO) {
        http.newCall(Request.Builder().url(client.tokenUrl).post(form).build()).execute().use { response ->
            val text = response.body?.string().orEmpty()
            val value = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: JsonObject(emptyMap())
            if (!response.isSuccessful) {
                val error = value.text("error")
                if (error == "invalid_grant" || error == "unauthorized_client" || error == "invalid_client")
                    throw purpose.authError(if (error == "invalid_client") "This build's Google Desktop client is not accepted. Check its client ID and secret."
                        else purpose.reconnectMessage)
                throw IOException("Google sign-in returned HTTP ${response.code}${error?.let { " ($it)" }.orEmpty()}.")
            }
            value
        }
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    companion object {
        /** The email claim of an ID token received directly from Google's token endpoint over TLS (no signature check needed). */
        fun emailFromIdToken(idToken: String): String? = runCatching {
            val payload = String(Base64.getUrlDecoder().decode(idToken.split('.')[1].trimEnd('=')), Charsets.UTF_8)
            (Json.parseToJsonElement(payload).jsonObject["email"] as? JsonPrimitive)?.contentOrNull
        }.getOrNull()

        fun browse(uri: URI) {
            if (java.awt.Desktop.isDesktopSupported() && java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.BROWSE))
                java.awt.Desktop.getDesktop().browse(uri)
            else Runtime.getRuntime().exec(arrayOf("rundll32", "url.dll,FileProtocolHandler", uri.toString()))
        }
    }
}
