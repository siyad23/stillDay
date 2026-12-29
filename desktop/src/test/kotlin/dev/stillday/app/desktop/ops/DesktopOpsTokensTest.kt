package dev.stillday.app.desktop.ops

import dev.stillday.app.desktop.DesktopStorage
import dev.stillday.app.desktop.drive.*
import dev.stillday.app.ops.OpsAuthException
import dev.stillday.app.ops.OpsSyncPhase
import dev.stillday.app.ops.SHEETS_SCOPE
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.URI
import java.net.URLDecoder
import java.util.Base64
import kotlin.concurrent.thread

class DesktopOpsTokensTest {
    @get:Rule val folder = TemporaryFolder()
    private val server = MockWebServer().apply { start() }
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    @After fun stop() { scope.cancel(); server.shutdown() }

    private val xor = object : SecretCipher {
        override fun seal(plain: ByteArray) = plain.map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
        override fun open(sealed: ByteArray) = seal(sealed)
    }
    private var clock = 1_000_000L
    private fun client() = OAuthClient("client-id.apps.googleusercontent.com", "secret", tokenUrl = server.url("/token").toString())
    private fun oauth(browser: (URI) -> Unit = {}) = GoogleOAuth(client(), openBrowser = browser, now = { clock })
    private fun tokens(root: File = folder.root) =
        DesktopOpsTokens(oauth(), RefreshTokenStore(File(root, "ops-tokens.bin"), xor), File(root, "ops-account.txt"), now = { clock })
    private fun form() = server.takeRequest().body.readUtf8().split('&').associate {
        URLDecoder.decode(it.substringBefore('='), Charsets.UTF_8) to URLDecoder.decode(it.substringAfter('='), Charsets.UTF_8)
    }
    private fun idToken(email: String) = "e30." + Base64.getUrlEncoder().withoutPadding().encodeToString("""{"email":"$email"}""".toByteArray()) + ".sig"

    @Test fun rememberedGrantIsStoredEncryptedAndSurvivesARestart() = runBlocking {
        val first = tokens()
        assertNull(first.account)
        first.remember(TokenGrant("me@example.com", "refresh-secret", "access-1", clock + 3_600_000))
        assertEquals("me@example.com", first.account)
        // The first access token comes from the sign-in itself: no request to Google.
        assertEquals("access-1", first.token())
        assertEquals(0, server.requestCount)
        assertFalse(File(folder.root, "ops-tokens.bin").readText().contains("refresh-secret"))
        assertEquals("me@example.com", File(folder.root, "ops-account.txt").readText().trim())

        // After a restart the account is known and the stored refresh token buys a new access token.
        server.enqueue(MockResponse().setBody("""{"access_token":"access-2","expires_in":3600}"""))
        val again = tokens()
        assertEquals("me@example.com", again.account)
        assertEquals("access-2", again.token())
        val request = form()
        assertEquals("refresh_token", request["grant_type"]); assertEquals("refresh-secret", request["refresh_token"])
        assertEquals("access-2", again.token())
        assertEquals(1, server.requestCount)
    }

    @Test fun expiredOrInvalidatedTokensAreRefreshed() = runBlocking {
        val tokens = tokens()
        tokens.remember(TokenGrant("me@example.com", "rt", "old", clock + 3_600_000))
        server.enqueue(MockResponse().setBody("""{"access_token":"after-expiry","expires_in":3600}"""))
        clock += 3_600_000 - 30_000 // within the last minute: refreshed early
        assertEquals("after-expiry", tokens.token())
        server.enqueue(MockResponse().setBody("""{"access_token":"after-401","expires_in":3600}"""))
        tokens.invalidate("after-expiry")
        assertEquals("after-401", tokens.token())
        assertEquals(2, server.requestCount)
    }

    @Test fun revokedGrantAsksToConnectSheetsAgain() = runBlocking {
        val tokens = tokens()
        tokens.remember(TokenGrant("me@example.com", "rt", "old", clock - 1))
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"invalid_grant"}"""))
        val error = runCatching { tokens.token() }.exceptionOrNull()
        assertTrue(error is OpsAuthException)
    }

    @Test fun forgetSignsOutWithoutTouchingOtherGrants() = runBlocking {
        val store = RefreshTokenStore(File(folder.root, "ops-tokens.bin"), xor)
        val tokens = DesktopOpsTokens(oauth(), store, File(folder.root, "ops-account.txt"), now = { clock })
        tokens.remember(TokenGrant("old@example.com", "rt-old", "a", clock + 3_600_000))
        tokens.remember(TokenGrant("me@example.com", "rt", "b", clock + 3_600_000))
        // Switching accounts drops the earlier account's grant.
        assertEquals(mapOf("me@example.com" to "rt"), store.read())
        tokens.forget()
        assertNull(tokens.account)
        assertTrue(store.read().isEmpty())
        assertFalse(File(folder.root, "ops-account.txt").exists())
        val error = runCatching { tokens.token() }.exceptionOrNull()
        assertTrue(error is OpsAuthException)
        assertEquals(0, server.requestCount)
        assertNull(tokens().account)
    }

    @Test fun missingRefreshTokenAsksToConnectAgain() = runBlocking {
        File(folder.root, "ops-account.txt").writeText("me@example.com")
        val tokens = tokens()
        assertEquals("me@example.com", tokens.account)
        assertTrue(runCatching { tokens.token() }.exceptionOrNull() is OpsAuthException)
    }

    @Test fun connectSignsInWithTheSheetsScopeAndDisconnectKeepsDriveSignIn() = runBlocking {
        val storage = DesktopStorage(folder.newFolder("data"))
        // Drive's own sign-in lives in another file and must survive disconnecting Sheets.
        RefreshTokenStore(storage.driveTokens, xor).put("me@example.com", "drive-rt")
        server.enqueue(MockResponse().setBody("""{"access_token":"at","expires_in":3600,"refresh_token":"sheets-rt",
            "scope":"openid $SHEETS_SCOPE","id_token":"${idToken("me@example.com")}"}"""))
        var asked = mapOf<String, String>()
        val browser: (URI) -> Unit = { uri ->
            asked = URI(uri.toString()).rawQuery.split('&').associate {
                URLDecoder.decode(it.substringBefore('='), Charsets.UTF_8) to URLDecoder.decode(it.substringAfter('='), Charsets.UTF_8)
            }
            thread { OkHttpClient().newCall(Request.Builder().url("${asked["redirect_uri"]}?state=${asked["state"]}&code=c").build()).execute().close() }
        }
        val repositoryScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            // The real clock, as DesktopOps' tokens use it.
            val ops = DesktopOps(storage.repository(scope = repositoryScope), storage, client(), scope, xor, GoogleOAuth(client(), openBrowser = browser))
            assertTrue(ops.configured)
            assertEquals(OpsSyncPhase.SIGNED_OUT, ops.sync.state.value.phase)
            assertEquals("me@example.com", ops.connect("me@example.com"))
            assertEquals("$SHEETS_SCOPE openid email", asked["scope"]); assertEquals("me@example.com", asked["login_hint"])
            assertEquals("me@example.com", ops.sync.state.value.account)
            assertEquals(OpsSyncPhase.IDLE, ops.sync.state.value.phase)
            assertEquals(mapOf("me@example.com" to "sheets-rt"), RefreshTokenStore(storage.opsTokens, xor).read())
            assertEquals("at", ops.tokens.token())

            ops.disconnect()
            assertNull(ops.sync.state.value.account)
            assertEquals(OpsSyncPhase.SIGNED_OUT, ops.sync.state.value.phase)
            assertTrue(RefreshTokenStore(storage.opsTokens, xor).read().isEmpty())
            assertEquals(mapOf("me@example.com" to "drive-rt"), RefreshTokenStore(storage.driveTokens, xor).read())
        } finally { repositoryScope.cancel() }
    }

    @Test fun checksLessOftenFromTheTray() {
        val storage = DesktopStorage(folder.newFolder("tray"))
        val repositoryScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            val unconfigured = DesktopOps(storage.repository(scope = repositoryScope), storage, OAuthClient("", ""), scope, xor)
            assertFalse(unconfigured.configured)
            assertTrue(runCatching { runBlocking { unconfigured.connect() } }.exceptionOrNull() is IllegalStateException)
            assertEquals(30_000L, unconfigured.interval())
            unconfigured.windowVisible = false
            assertEquals(120_000L, unconfigured.interval())
            unconfigured.windowVisible = true
            assertEquals(30_000L, unconfigured.interval())
        } finally { repositoryScope.cancel() }
    }
}
