package dev.stillday.app.desktop.ops

import dev.stillday.app.data.AtomicTextFile
import dev.stillday.app.data.PlannerRepository
import dev.stillday.app.desktop.DesktopStorage
import dev.stillday.app.desktop.drive.*
import dev.stillday.app.ops.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

/**
 * Sheets access tokens on the PC: the connected account in [accountFile], its refresh token in an encrypted
 * [RefreshTokenStore] of its own (separate from Drive's, so disconnecting one never signs out the other), and the
 * current access token cached until shortly before it expires.
 */
class DesktopOpsTokens(private val oauth: GoogleOAuth, private val store: RefreshTokenStore, accountFile: File,
    private val now: () -> Long = System::currentTimeMillis) : OpsTokens {
    private val file = AtomicTextFile(accountFile)
    private val mutex = Mutex()
    @Volatile private var current: String? = runCatching { if (file.exists()) file.read().trim().takeIf { it.isNotEmpty() } else null }.getOrNull()
    /** The access token and the account it belongs to. */
    @Volatile private var cached: Pair<String, AccessToken>? = null

    override val account: String? get() = current

    /** Keeps a fresh sign-in, replacing any earlier account's grant. */
    @Synchronized fun remember(grant: TokenGrant) {
        current?.takeIf { !it.equals(grant.account, ignoreCase = true) }?.let { store.remove(it) }
        store.put(grant.account, grant.refreshToken)
        file.write(grant.account)
        cached = grant.account to AccessToken(grant.accessToken, grant.expiresAtMillis)
        current = grant.account
    }

    /** Forgets the sign-in on this PC. Google access is not revoked: that would end the grant Drive may share. */
    @Synchronized fun forget() {
        current?.let { runCatching { store.remove(it) } }
        current = null
        cached = null
        file.delete()
    }

    override suspend fun token(): String = mutex.withLock {
        val account = current ?: throw OpsAuthException("Connect Google Sheets first.")
        cached?.takeIf { it.first == account && it.second.expiresAtMillis - 60_000 > now() }?.let { return@withLock it.second.token }
        val refresh = store.read()[account] ?: throw OpsAuthException()
        val fresh = oauth.refresh(refresh, OAuthPurpose.SHEETS)
        // Disconnected or switched meanwhile: don't cache a token for an account that is no longer connected.
        if (current == account) cached = account to fresh
        fresh.token
    }

    override suspend fun invalidate(token: String) { if (cached?.second?.token == token) cached = null }
}

/**
 * Ops on the PC: Google Sheets sign-in through the browser and the [OpsSync] engine. The sheet is checked every 30 s
 * while the window is open and every 2 minutes while Stillday waits in the tray; edits in the app go out within seconds.
 */
class DesktopOps(private val repository: PlannerRepository, storage: DesktopStorage, client: OAuthClient, private val scope: CoroutineScope,
    cipher: SecretCipher, private val oauth: GoogleOAuth = GoogleOAuth(client), api: ((OpsTokens) -> SheetsApi) = { SheetsApi(it) }) {
    /** False when this build has no Desktop OAuth client. */
    val configured = client.configured
    val tokens = DesktopOpsTokens(oauth, RefreshTokenStore(storage.opsTokens, cipher), storage.opsAccount)
    /** Main.kt keeps this in step with the window; see [DesktopApp.windowVisible][dev.stillday.app.desktop.DesktopApp.windowVisible]. */
    @Volatile var windowVisible = true
    val sync = OpsSync(repository, tokens, api(tokens), OpsBaseStore(storage.opsBase), scope,
        interval = { interval() })

    /** How long sync waits between checks of the sheets. */
    fun interval(): Long = if (windowVisible) VISIBLE_INTERVAL else TRAY_INTERVAL

    fun start() {
        scope.launch {
            runCatching { repository.initialize() }
            sync.start()
        }
    }

    fun stop() = sync.stop()

    /** Opens the browser for Google sign-in with the Sheets scope and returns the account that granted it. */
    suspend fun connect(loginHint: String? = null): String {
        check(configured) { "Google Sheets is not set up in this build of Stillday." }
        val grant = oauth.signIn(loginHint, purpose = OAuthPurpose.SHEETS)
        tokens.remember(grant)
        sync.accountChanged()
        return grant.account
    }

    /** Stops syncing. The spreadsheets and the rows already in Stillday stay as they are. */
    fun disconnect() {
        tokens.forget()
        sync.accountChanged()
    }

    companion object {
        const val VISIBLE_INTERVAL = 30_000L
        const val TRAY_INTERVAL = 120_000L
    }
}
