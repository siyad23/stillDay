package dev.stillday.app.desktop.drive

import com.sun.jna.Platform
import com.sun.jna.platform.win32.Crypt32Util
import dev.stillday.app.backup.DriveAuthException
import dev.stillday.app.backup.DriveTokens
import dev.stillday.app.data.AtomicTextFile
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Base64

/** Encrypts secrets at rest. */
interface SecretCipher {
    fun seal(plain: ByteArray): ByteArray
    fun open(sealed: ByteArray): ByteArray
}

/** Windows DPAPI: only the same Windows user on the same PC can decrypt. */
object Dpapi : SecretCipher {
    val available get() = Platform.isWindows()
    override fun seal(plain: ByteArray): ByteArray = Crypt32Util.cryptProtectData(plain)
    override fun open(sealed: ByteArray): ByteArray = Crypt32Util.cryptUnprotectData(sealed)
}

/** Refresh tokens by account, stored as one encrypted file. */
class RefreshTokenStore(file: File, private val cipher: SecretCipher) {
    private val file = AtomicTextFile(file)
    private val serializer = MapSerializer(String.serializer(), String.serializer())

    @Synchronized fun read(): Map<String, String> = runCatching {
        if (!file.exists()) emptyMap() else Json.decodeFromString(serializer,
            String(cipher.open(Base64.getDecoder().decode(file.read().trim())), Charsets.UTF_8))
    }.getOrDefault(emptyMap())

    @Synchronized fun put(account: String, token: String) = write(read() + (account to token))
    @Synchronized fun remove(account: String) = write(read() - account)

    private fun write(tokens: Map<String, String>) {
        if (tokens.isEmpty()) { file.delete(); return }
        file.write(Base64.getEncoder().encodeToString(cipher.seal(Json.encodeToString(serializer, tokens).toByteArray(Charsets.UTF_8))))
    }
}

/** Access tokens for [DriveApi][dev.stillday.app.backup.DriveApi], refreshed from the stored grant and cached until shortly before expiry. */
class DesktopDriveTokens(private val oauth: GoogleOAuth, private val store: RefreshTokenStore,
    private val now: () -> Long = System::currentTimeMillis) : DriveTokens {
    private val mutex = Mutex()
    private val cache = mutableMapOf<String, AccessToken>()

    fun remember(grant: TokenGrant) {
        store.put(grant.account, grant.refreshToken)
        synchronized(cache) { cache[grant.account] = AccessToken(grant.accessToken, grant.expiresAtMillis) }
    }

    fun forget(account: String) {
        store.remove(account)
        synchronized(cache) { cache.remove(account) }
    }

    override suspend fun token(account: String): String = mutex.withLock {
        synchronized(cache) { cache[account] }?.takeIf { it.expiresAtMillis - 60_000 > now() }?.let { return@withLock it.token }
        val refresh = store.read()[account] ?: throw DriveAuthException()
        val fresh = oauth.refresh(refresh)
        synchronized(cache) { cache[account] = fresh }
        fresh.token
    }

    override suspend fun invalidate(token: String) { synchronized(cache) { cache.entries.removeIf { it.value.token == token } } }
}
