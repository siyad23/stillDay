package dev.stillday.app.desktop.drive

import dev.stillday.app.backup.DriveAuthException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.net.URI
import java.net.URLDecoder
import java.util.Base64
import kotlin.concurrent.thread

class GoogleOAuthTest {
    private val server = MockWebServer().apply { start() }
    @After fun stop() = server.shutdown()

    private fun client() = OAuthClient("client-id.apps.googleusercontent.com", "secret", tokenUrl = server.url("/token").toString())
    private fun idToken(email: String) = "e30." + Base64.getUrlEncoder().withoutPadding().encodeToString("""{"email":"$email"}""".toByteArray()) + ".sig"
    private fun query(url: String) = URI(url).rawQuery.split('&').associate {
        URLDecoder.decode(it.substringBefore('='), Charsets.UTF_8) to URLDecoder.decode(it.substringAfter('='), Charsets.UTF_8)
    }

    @Test fun pkceMatchesTheRfcExample() {
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", Pkce.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
        val verifier = Pkce.verifier()
        assertEquals(43, verifier.length)
        assertTrue(verifier.matches(Regex("[A-Za-z0-9_-]+")))
        assertNotEquals(Pkce.state(), Pkce.state())
    }

    @Test fun loopbackRequestYieldsTheCodeOnlyWithTheRightState() {
        assertEquals(Callback.Code("4/0Ab_c d"), LoopbackCallback.parse("GET /?state=abc&code=4%2F0Ab_c+d&scope=x HTTP/1.1", "abc"))
        assertTrue(LoopbackCallback.parse("GET /?state=evil&code=123 HTTP/1.1", "abc") is Callback.Failure)
        assertTrue(LoopbackCallback.parse("GET /?code=123 HTTP/1.1", "abc") is Callback.Failure)
        assertEquals(Callback.Failure("Google Drive access was not granted."), LoopbackCallback.parse("GET /?state=abc&error=access_denied HTTP/1.1", "abc"))
        assertTrue(LoopbackCallback.parse("GET /?state=abc HTTP/1.1", "abc") is Callback.Failure)
        assertEquals(Callback.Other, LoopbackCallback.parse("GET /favicon.ico HTTP/1.1", "abc"))
        assertEquals(Callback.Other, LoopbackCallback.parse("POST /?state=abc&code=1 HTTP/1.1", "abc"))
        assertEquals(Callback.Other, LoopbackCallback.parse("", "abc"))
    }

    @Test fun authorizationUrlAsksForOfflineDriveAppDataWithS256() {
        val url = GoogleOAuth(client()).authorizationUrl("http://127.0.0.1:5000/", "challenge", "state", "me@example.com")
        val q = query(url)
        assertTrue(url.startsWith("https://accounts.google.com/o/oauth2/v2/auth?"))
        assertEquals("S256", q["code_challenge_method"]); assertEquals("challenge", q["code_challenge"])
        assertEquals("http://127.0.0.1:5000/", q["redirect_uri"]); assertEquals("offline", q["access_type"])
        assertEquals("$DRIVE_SCOPE openid email", q["scope"]); assertEquals("me@example.com", q["login_hint"])
    }

    @Test fun fullSignInThroughTheLoopbackListener() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"access_token":"at","expires_in":3599,"refresh_token":"rt",
            "scope":"openid $DRIVE_SCOPE https://www.googleapis.com/auth/userinfo.email","id_token":"${idToken("me@example.com")}"}"""))
        var verifierChallenge = ""
        val browser: (URI) -> Unit = { uri ->
            val q = query(uri.toString())
            verifierChallenge = q.getValue("code_challenge")
            // The "browser" first asks for a favicon, then follows Google's redirect back with the code.
            thread {
                val http = OkHttpClient()
                val redirect = q.getValue("redirect_uri")
                http.newCall(Request.Builder().url(redirect + "favicon.ico").build()).execute().close()
                http.newCall(Request.Builder().url("${redirect}?state=${q["state"]}&code=the-code").build()).execute().use {
                    assertEquals(200, it.code)
                }
            }
        }
        val grant = GoogleOAuth(client(), openBrowser = browser, now = { 1_000L }).signIn(timeoutMillis = 10_000)
        assertEquals(TokenGrant("me@example.com", "rt", "at", 1_000L + 3_599_000), grant)
        val form = server.takeRequest().body.readUtf8().split('&').associate {
            URLDecoder.decode(it.substringBefore('='), Charsets.UTF_8) to URLDecoder.decode(it.substringAfter('='), Charsets.UTF_8)
        }
        assertEquals("authorization_code", form["grant_type"]); assertEquals("the-code", form["code"])
        assertEquals(verifierChallenge, Pkce.challenge(form.getValue("code_verifier")))
        assertTrue(form.getValue("redirect_uri").startsWith("http://127.0.0.1:"))
    }

    @Test fun signInWithoutTheDriveScopeIsRefused() {
        server.enqueue(MockResponse().setBody("""{"access_token":"at","refresh_token":"rt","scope":"openid email","id_token":"${idToken("a@b.c")}"}"""))
        val browser: (URI) -> Unit = { uri -> val q = query(uri.toString())
            thread { OkHttpClient().newCall(Request.Builder().url("${q["redirect_uri"]}?state=${q["state"]}&code=c").build()).execute().close() } }
        val error = runCatching { runBlocking { GoogleOAuth(client(), openBrowser = browser).signIn(timeoutMillis = 10_000) } }.exceptionOrNull()
        assertTrue(error is DriveAuthException)
    }

    @Test fun revokedRefreshTokenAsksToReconnect() {
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"invalid_grant"}"""))
        val error = runCatching { runBlocking { GoogleOAuth(client()).refresh("old") } }.exceptionOrNull()
        assertTrue(error is DriveAuthException)
    }

    private fun signInThroughFakeBrowser(purpose: OAuthPurpose, onUrl: (Map<String, String>) -> Unit = {}): Result<TokenGrant> {
        val browser: (URI) -> Unit = { uri -> val q = query(uri.toString()); onUrl(q)
            thread { OkHttpClient().newCall(Request.Builder().url("${q["redirect_uri"]}?state=${q["state"]}&code=c").build()).execute().close() } }
        return runCatching { runBlocking { GoogleOAuth(client(), openBrowser = browser).signIn(timeoutMillis = 10_000, purpose = purpose) } }
    }

    @Test fun sheetsSignInAsksForTheSpreadsheetsScopeAndKeepsDriveUnchanged() {
        val oauth = GoogleOAuth(client())
        val sheets = query(oauth.authorizationUrl("http://127.0.0.1:5000/", "challenge", "state", null, OAuthPurpose.SHEETS))
        assertEquals("https://www.googleapis.com/auth/spreadsheets openid email", sheets["scope"])
        assertEquals("offline", sheets["access_type"]); assertEquals("consent", sheets["prompt"])
        assertFalse(sheets.containsKey("login_hint"))
        assertEquals("$DRIVE_SCOPE openid email", query(oauth.authorizationUrl("http://127.0.0.1:5000/", "c", "s", null))["scope"])
        assertEquals(Callback.Failure("Google Sheets access was not granted."),
            LoopbackCallback.parse("GET /?state=abc&error=access_denied HTTP/1.1", "abc", OAuthPurpose.SHEETS.deniedMessage))
    }

    @Test fun sheetsSignInReturnsTheGrantWhenTheScopeIsGranted() {
        server.enqueue(MockResponse().setBody("""{"access_token":"at","expires_in":3600,"refresh_token":"rt",
            "scope":"openid ${dev.stillday.app.ops.SHEETS_SCOPE} https://www.googleapis.com/auth/userinfo.email","id_token":"${idToken("me@example.com")}"}"""))
        var scope = ""
        val grant = signInThroughFakeBrowser(OAuthPurpose.SHEETS) { scope = it.getValue("scope") }.getOrThrow()
        assertEquals("me@example.com", grant.account); assertEquals("rt", grant.refreshToken)
        assertTrue(scope.startsWith(dev.stillday.app.ops.SHEETS_SCOPE))
    }

    @Test fun sheetsSignInWithoutTheSpreadsheetsScopeIsRefusedWithAnOpsError() {
        // The user unticked the spreadsheets permission, or a Drive-only grant came back.
        server.enqueue(MockResponse().setBody("""{"access_token":"at","refresh_token":"rt","scope":"openid email $DRIVE_SCOPE","id_token":"${idToken("a@b.c")}"}"""))
        val error = signInThroughFakeBrowser(OAuthPurpose.SHEETS).exceptionOrNull()
        assertTrue(error is dev.stillday.app.ops.OpsAuthException)
        assertEquals("Stillday needs permission to edit your spreadsheets. Connect again and allow it.", error!!.message)
    }

    @Test fun revokedSheetsRefreshTokenAsksToConnectSheetsAgain() {
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"invalid_grant"}"""))
        val error = runCatching { runBlocking { GoogleOAuth(client()).refresh("old", OAuthPurpose.SHEETS) } }.exceptionOrNull()
        assertTrue(error is dev.stillday.app.ops.OpsAuthException)
        assertFalse(error is DriveAuthException)
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"invalid_client"}"""))
        val client = runCatching { runBlocking { GoogleOAuth(client()).refresh("old", OAuthPurpose.SHEETS) } }.exceptionOrNull()
        assertTrue(client is dev.stillday.app.ops.OpsAuthException)
        assertTrue(client!!.message!!.contains("Desktop client"))
    }

    @Test fun refreshTokensAreStoredEncrypted() {
        val file = kotlin.io.path.createTempFile().toFile()
        val xor = object : SecretCipher {
            override fun seal(plain: ByteArray) = plain.map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
            override fun open(sealed: ByteArray) = seal(sealed)
        }
        val store = RefreshTokenStore(file, xor)
        store.put("a@example.com", "refresh-secret")
        assertFalse(file.readText().contains("refresh-secret"))
        assertEquals(mapOf("a@example.com" to "refresh-secret"), RefreshTokenStore(file, xor).read())
        store.remove("a@example.com")
        assertTrue(store.read().isEmpty())
        if (Dpapi.available) assertArrayEquals("x".toByteArray(), Dpapi.open(Dpapi.seal("x".toByteArray())))
    }

    @Test fun idTokenEmailIsRead() {
        assertEquals("me@example.com", GoogleOAuth.emailFromIdToken(idToken("me@example.com")))
        assertNull(GoogleOAuth.emailFromIdToken("garbage"))
    }
}
