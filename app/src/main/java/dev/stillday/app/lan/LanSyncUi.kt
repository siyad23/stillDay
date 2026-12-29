package dev.stillday.app.lan

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import dev.stillday.domain.lan.PairingCode
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/** Settings section: pair with the Stillday desktop app and see the same-Wi-Fi sync status. */
@Composable fun LanSyncControls(manager: LanSyncManager) {
    val state by manager.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var paired by remember { mutableStateOf(manager.pairing != null) }
    var message by remember { mutableStateOf<String?>(null) }
    var typing by remember { mutableStateOf(false) }
    var confirmUnpair by remember { mutableStateOf(false) }

    fun run(task: suspend () -> Unit) = scope.launch {
        message = runCatching { task() }.exceptionOrNull()?.message
        paired = manager.pairing != null
    }

    fun scan() {
        val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
        GmsBarcodeScanning.getClient(context, options).startScan()
            .addOnSuccessListener { barcode -> barcode.rawValue?.let { text -> run { manager.pair(PairingCode.parse(text)) } } }
            .addOnFailureListener { message = "The scanner isn't available on this phone. Type the code instead." }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!paired) {
            Text("On the same Wi-Fi, changes appear on the other device within a second. Elsewhere, Google Drive keeps them in sync.",
                style = MaterialTheme.typography.bodyMedium)
            Text("In Stillday on your PC, open Settings → Sync with your phone, then scan the code it shows.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = ::scan) { Text("Scan code") }
                OutlinedButton(onClick = { typing = true }) { Text("Type code") }
            }
        } else {
            Text(statusText(state), style = MaterialTheme.typography.bodyMedium)
            state.conflict?.let { conflict ->
                Text("This phone and your PC both have different planners. Choose which one to keep; the other is saved as a safety copy.",
                    style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { run { manager.resolve(conflict, usePc = false) } }) { Text("Keep this phone") }
                    OutlinedButton(onClick = { run { manager.resolve(conflict, usePc = true) } }) { Text("Use PC") }
                }
            }
            TextButton(onClick = { confirmUnpair = true }) { Text("Unpair") }
        }
        message?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    }

    if (typing) {
        var code by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { typing = false },
            title = { Text("Type the pairing code") },
            text = {
                OutlinedTextField(code, { code = it.uppercase() }, label = { Text("Code shown on your PC") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters))
            },
            confirmButton = { TextButton(onClick = { typing = false; run { manager.pairTyped(code) } }) { Text("Pair") } },
            dismissButton = { TextButton(onClick = { typing = false }) { Text("Cancel") } })
    }
    if (confirmUnpair) {
        AlertDialog(onDismissRequest = { confirmUnpair = false },
            title = { Text("Unpair from your PC?") },
            text = { Text("Your planner stays on both devices. They keep syncing through Google Drive if it's connected.") },
            confirmButton = { TextButton(onClick = { confirmUnpair = false; run { manager.unpair() } }) { Text("Unpair") } },
            dismissButton = { TextButton(onClick = { confirmUnpair = false }) { Text("Cancel") } })
    }
}

private fun statusText(state: LanSyncState): String = when (state.phase) {
    LanSyncPhase.OFF -> "Paired. Connects when Stillday is open."
    LanSyncPhase.CONNECTING -> state.message ?: "Looking for your PC on this Wi-Fi."
    LanSyncPhase.SYNCING -> "Syncing with your PC."
    LanSyncPhase.SYNCED -> state.message ?: "Connected to your PC. Up to date" +
        (if (state.lastSynced > 0) " as of ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(state.lastSynced))}." else ".")
    LanSyncPhase.CONFLICT -> "Choose which planner to keep."
    LanSyncPhase.ERROR -> state.message ?: "Sync with your PC stopped. It will try again."
}
