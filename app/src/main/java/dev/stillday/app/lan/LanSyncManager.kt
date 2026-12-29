package dev.stillday.app.lan

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import dev.stillday.app.backup.*
import dev.stillday.app.data.PlannerRepository
import dev.stillday.app.data.plannerJson
import dev.stillday.domain.lan.LanCrypto
import dev.stillday.domain.lan.PairingCode
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.File
import java.net.InetSocketAddress
import java.security.KeyStore
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The paired PC. [peerId] is unknown until the first connection after a typed code. */
@Serializable data class LanPairing(val peerId: String?, val name: String, val host: String, val port: Int)

/** Pairing details in private preferences; the key itself is encrypted with a non-exportable Android Keystore key. */
class LanPairingStore(context: Context) {
    private val prefs = context.getSharedPreferences("lan_sync", Context.MODE_PRIVATE)

    val deviceId: String get() = prefs.getString("device_id", null) ?: LanCrypto.newDeviceId().also { prefs.edit().putString("device_id", it).apply() }

    fun read(): Pair<LanPairing, ByteArray>? {
        val pairing = prefs.getString("pairing", null)?.let { runCatching { plannerJson.decodeFromString<LanPairing>(it) }.getOrNull() } ?: return null
        val key = prefs.getString("key", null)?.let { runCatching { decrypt(it) }.getOrNull() } ?: return null
        return pairing to key
    }

    fun save(pairing: LanPairing, key: ByteArray) {
        prefs.edit().putString("pairing", plannerJson.encodeToString(pairing)).putString("key", encrypt(key)).apply()
    }

    fun update(pairing: LanPairing) { prefs.edit().putString("pairing", plannerJson.encodeToString(pairing)).apply() }

    fun clear() { prefs.edit().remove("pairing").remove("key").remove("link").apply() }

    /** The sync engine's record of the last copy shared with the PC. */
    val links = object : DriveLinkStore {
        override fun read(): DriveLink? = prefs.getString("link", null)?.let { runCatching { plannerJson.decodeFromString<DriveLink>(it) }.getOrNull() }
        override fun save(link: DriveLink?) { prefs.edit().apply { if (link == null) remove("link") else putString("link", plannerJson.encodeToString(link)) }.commit() }
    }

    private fun secret(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        }.generateKey()
    }

    private fun encrypt(plain: ByteArray): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, secret()) }
        return Base64.encodeToString(cipher.iv + cipher.doFinal(plain), Base64.NO_WRAP)
    }

    private fun decrypt(text: String): ByteArray {
        val bytes = Base64.decode(text, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, bytes, 0, 12)) }
        return cipher.doFinal(bytes, 12, bytes.size - 12)
    }

    private companion object { const val ALIAS = "stillday-lan-pairing" }
}

/** Finds PCs announcing Stillday on the local network. Service names are `Stillday-<device id>`. */
class LanDiscovery(context: Context) {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val found = ConcurrentHashMap<String, InetSocketAddress>()
    private val resolving = kotlinx.coroutines.sync.Mutex()
    private var listener: NsdManager.DiscoveryListener? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Addresses of discovered PCs, by device id. */
    fun addresses(): Map<String, InetSocketAddress> = found.toMap()

    fun start() {
        if (listener != null) return
        val discovery = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { listener = null }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceLost(service: NsdServiceInfo) { found.remove(idOf(service) ?: return) }
            override fun onServiceFound(service: NsdServiceInfo) { if (idOf(service) != null) scope.launch { resolve(service) } }
        }
        listener = discovery
        runCatching { nsd.discoverServices("$LAN_SERVICE_TYPE.", NsdManager.PROTOCOL_DNS_SD, discovery) }.onFailure { listener = null }
    }

    fun stop() {
        listener?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        listener = null
    }

    private fun idOf(service: NsdServiceInfo) = service.serviceName.takeIf { it.startsWith("Stillday-") }?.removePrefix("Stillday-")

    /** Older Android versions resolve one service at a time. */
    @Suppress("DEPRECATION")
    private suspend fun resolve(service: NsdServiceInfo) = resolving.withLockSafely {
        val done = CompletableDeferred<NsdServiceInfo?>()
        nsd.resolveService(service, object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) { done.complete(null) }
            override fun onServiceResolved(serviceInfo: NsdServiceInfo) { done.complete(serviceInfo) }
        })
        val resolved = withTimeoutOrNull(5_000) { done.await() } ?: return@withLockSafely
        val host = resolved.host ?: return@withLockSafely
        found[idOf(resolved) ?: return@withLockSafely] = InetSocketAddress(host, resolved.port)
    }

    private suspend fun kotlinx.coroutines.sync.Mutex.withLockSafely(block: suspend () -> Unit) {
        lock(); try { block() } finally { unlock() }
    }
}

/**
 * Same-Wi-Fi sync with the paired PC. Connected only while Stillday is visible (Android limits background
 * networking); edits made in the background reach the PC through Drive, or here when the app is next opened.
 */
class LanSyncManager(private val context: Context, private val repository: PlannerRepository,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)) {
    private val store = LanPairingStore(context)
    private val discovery = LanDiscovery(context)
    private val local = RepositoryBackupStore(context, repository)
    private val bases get() = FileBackupBases(File(context.noBackupFilesDir, "lan-sync-base"))
    private var client: LanSyncClient? = null
    private var forwarding: Job? = null
    @Volatile private var visible = false
    /** Showing, hiding, pairing and unpairing happen one at a time. */
    private val changing = kotlinx.coroutines.sync.Mutex()
    private val mutable = MutableStateFlow(LanSyncState())
    val state: StateFlow<LanSyncState> = mutable.asStateFlow()
    val pairing: LanPairing? get() = store.read()?.first

    fun start() {
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) { visible = true; scope.launch { changing.withLock { if (visible) connect() } } }
            override fun onStop(owner: LifecycleOwner) { visible = false; scope.launch { changing.withLock { if (!visible) disconnect() } } }
        })
        scope.launch {
            repository.initialize()
            repository.state.filter { it.ready }.map { it.data to it.preferences }.distinctUntilChanged().collect { client?.localChanged() }
        }
    }

    /** Pairs with the PC from its QR code. */
    suspend fun pair(code: PairingCode) = replace(LanPairing(code.deviceId, "your PC", code.host, code.port), code.key)

    /** Pairs from a typed code; the PC is found on the network. */
    suspend fun pairTyped(text: String) = replace(LanPairing(null, "your PC", "", 0), PairingCode.parseTyped(text))

    suspend fun unpair() = changing.withLock {
        disconnect()
        store.clear(); bases.clear()
        mutable.value = LanSyncState()
    }

    suspend fun resolve(conflict: BackupConflict, usePc: Boolean) { client?.resolve(conflict, usePc) }

    private suspend fun replace(pairing: LanPairing, key: ByteArray) = changing.withLock {
        disconnect()
        store.clear(); bases.clear()
        store.save(pairing, key)
        if (visible) connect()
    }

    private suspend fun connect() {
        if (client != null) return
        val (pairing, key) = store.read() ?: return
        discovery.start()
        val created = LanSyncClient(local, store.links, bases, key, store.deviceId, pairing.peerId, "your PC",
            addresses = { addresses() }, scope = scope, onPeerId = { id -> store.read()?.first?.takeIf { it.peerId == null }?.let { store.update(it.copy(peerId = id)) } })
        client = created
        forwarding = scope.launch { created.state.collect { mutable.value = it } }
        created.start()
    }

    private suspend fun disconnect() {
        discovery.stop()
        client?.stop(); client = null
        forwarding?.cancel(); forwarding = null
        if (store.read() != null) mutable.value = mutable.value.copy(phase = LanSyncPhase.OFF)
    }

    /** The PC's discovered address first, then the address from its QR code; after a typed code, every PC found. */
    private fun addresses(): List<InetSocketAddress> {
        val pairing = store.read()?.first ?: return emptyList()
        val discovered = discovery.addresses()
        val known = pairing.peerId?.let { discovered[it] }
        val hinted = pairing.host.takeIf { it.isNotBlank() && pairing.port > 0 }?.let { InetSocketAddress(it, pairing.port) }
        return if (pairing.peerId == null) discovered.values.toList() else listOfNotNull(known, hinted).distinct()
    }
}
