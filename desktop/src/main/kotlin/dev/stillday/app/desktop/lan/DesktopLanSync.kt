package dev.stillday.app.desktop.lan

import dev.stillday.app.backup.BackupLocalStore
import dev.stillday.app.data.AtomicTextFile
import dev.stillday.app.data.PlannerRepository
import dev.stillday.app.desktop.drive.SecretCipher
import dev.stillday.app.lan.LAN_SERVICE_TYPE
import dev.stillday.app.lan.LanKeys
import dev.stillday.app.lan.LanServer
import dev.stillday.domain.lan.LanCrypto
import dev.stillday.domain.lan.PairingCode
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.net.BindException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Base64
import javax.jmdns.JmmDNS
import javax.jmdns.ServiceInfo

@Serializable data class PairedPhone(val deviceId: String, val key: String, val pairedAt: Long)

/** Phones paired with this PC, encrypted at rest (DPAPI on Windows). */
class LanPairings(file: File, private val cipher: SecretCipher) {
    private val file = AtomicTextFile(file)
    private val serializer = MapSerializer(String.serializer(), PairedPhone.serializer())

    @Synchronized fun read(): Map<String, PairedPhone> = runCatching {
        if (!file.exists()) emptyMap() else Json.decodeFromString(serializer,
            String(cipher.open(Base64.getDecoder().decode(file.read().trim())), Charsets.UTF_8))
    }.getOrDefault(emptyMap())

    @Synchronized fun write(phones: Map<String, PairedPhone>) =
        file.write(Base64.getEncoder().encodeToString(cipher.seal(Json.encodeToString(serializer, phones).toByteArray(Charsets.UTF_8))))
}

data class DesktopLanState(val port: Int = -1, val paired: List<PairedPhone> = emptyList(), val connected: Set<String> = emptySet(),
    val pairing: PairingCode? = null, val error: String? = null)

/**
 * Same-Wi-Fi sync, PC side: serves this PC's planner to paired phones, announces itself on the local network as
 * `Stillday-<device id>`, and pushes every change to connected phones at once.
 */
class DesktopLanSync(root: File, private val local: BackupLocalStore, private val repository: PlannerRepository,
    private val scope: CoroutineScope, cipher: SecretCipher, private val preferredPort: Int = PREFERRED_PORT,
    private val announce: Boolean = true, private val now: () -> Long = System::currentTimeMillis) {
    private val idFile = File(root, "lan-device-id.txt")
    private val pairings = LanPairings(File(root, "lan-pairings.bin"), cipher)
    val deviceId: String = runCatching { idFile.readText().trim() }.getOrNull()?.takeIf { it.isNotBlank() }
        ?: LanCrypto.newDeviceId().also { root.mkdirs(); idFile.writeText(it) }
    @Volatile private var showing: ByteArray? = null
    private val mutable = MutableStateFlow(DesktopLanState(paired = pairings.read().values.toList()))
    val state: StateFlow<DesktopLanState> = mutable.asStateFlow()
    private var server: LanServer? = null
    private var mdns: JmmDNS? = null
    private var watcher: Job? = null

    private val keys = object : LanKeys {
        override fun keyFor(deviceId: String): ByteArray? =
            pairings.read()[deviceId]?.let { Base64.getDecoder().decode(it.key) } ?: showing
        override fun accepted(deviceId: String, key: ByteArray) {
            val current = pairings.read()
            if (current[deviceId]?.key != Base64.getEncoder().encodeToString(key)) {
                pairings.write(current + (deviceId to PairedPhone(deviceId, Base64.getEncoder().encodeToString(key), now())))
            }
            if (showing?.contentEquals(key) == true) showing = null
            mutable.value = mutable.value.copy(paired = pairings.read().values.toList(), pairing = null)
        }
    }

    /** This PC's revision, shared by all connections; recomputed only when records or settings change. */
    private val revisions: StateFlow<String?> = repository.state.filter { it.ready }.map { it.data to it.preferences }
        .distinctUntilChanged().map { runCatching { local.read().hash }.getOrNull() }.filterNotNull()
        .stateIn(scope, SharingStarted.Eagerly, null)

    fun start() {
        if (server != null) return
        fun listen(port: Int) = LanServer(deviceId, keys, local, revisions.filterNotNull(), scope, port).also { server = it }.start()
        // A fixed port lets a phone reconnect to the address it remembers; any free port if another program has it.
        val port = try { listen(preferredPort) } catch (_: BindException) { listen(0) }
        mutable.value = mutable.value.copy(port = port, error = null)
        if (announce) scope.launch(Dispatchers.IO) {
            runCatching {
                mdns = JmmDNS.Factory.getInstance().also {
                    it.registerService(ServiceInfo.create("$LAN_SERVICE_TYPE.local.", "Stillday-$deviceId", port, "Stillday"))
                }
            }.onFailure { mutable.value = mutable.value.copy(error = "Phones can't find this PC automatically: ${it.message}") }
        }
        watcher = scope.launch {
            while (isActive) {
                val connected = server?.connected?.toSet().orEmpty()
                if (connected != mutable.value.connected) mutable.value = mutable.value.copy(connected = connected)
                delay(1_000)
            }
        }
    }

    /** Shows a new pairing code; the first phone that proves it holds the key is paired. */
    fun startPairing(): PairingCode {
        val key = LanCrypto.newKey().also { showing = it }
        return PairingCode(key, deviceId, lanAddress() ?: "", mutable.value.port).also { mutable.value = mutable.value.copy(pairing = it) }
    }

    fun cancelPairing() { showing = null; mutable.value = mutable.value.copy(pairing = null) }

    fun unpair(deviceId: String) {
        pairings.write(pairings.read() - deviceId)
        mutable.value = mutable.value.copy(paired = pairings.read().values.toList())
        server?.disconnect(deviceId)
    }

    internal fun failed(error: Throwable) { mutable.value = mutable.value.copy(port = -1, error = "Wi-Fi sync couldn't start: ${error.message}") }

    fun stop() {
        watcher?.cancel()
        server?.close(); server = null
        runCatching { mdns?.unregisterAllServices(); mdns?.close() }; mdns = null
    }

    companion object {
        const val PREFERRED_PORT = 48731

        /** The PC's address on the home network, skipping virtual adapters (Hyper-V, WSL, VPNs, VirtualBox). */
        fun lanAddress(): String? = runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback && !it.isVirtual && !it.isPointToPoint }
                .sortedBy { if (Regex("virtual|hyper-v|vethernet|vmware|vbox|wsl|tap|tun", RegexOption.IGNORE_CASE).containsMatchIn(it.displayName)) 1 else 0 }
                .flatMap { nic -> nic.inetAddresses.toList().filterIsInstance<Inet4Address>().filter { it.isSiteLocalAddress } }
                .firstOrNull()?.hostAddress
        }.getOrNull()
    }
}
