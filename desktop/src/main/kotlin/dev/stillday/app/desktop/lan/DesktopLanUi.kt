package dev.stillday.app.desktop.lan

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import dev.stillday.app.ui.QuietCard
import dev.stillday.app.ui.SectionTitle
import java.text.DateFormat
import java.util.Date

/** Settings section on the PC: pair a phone by QR code and see which phones are connected. */
@Composable fun DesktopLanControls(lan: DesktopLanSync) {
    val state by lan.state.collectAsState()
    var confirm by remember { mutableStateOf<PairedPhone?>(null) }
    SectionTitle("Sync with your phone")
    QuietCard {
        Text("On the same Wi-Fi, changes appear on the other device within a second. Elsewhere, Google Drive keeps them in sync.",
            style = MaterialTheme.typography.bodyMedium)
        if (state.paired.isEmpty()) Text("No phone paired yet.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        state.paired.sortedBy { it.pairedAt }.forEachIndexed { index, phone ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text("Phone ${index + 1}", style = MaterialTheme.typography.titleSmall)
                    Text(if (phone.deviceId in state.connected) "Connected now" else
                        "Paired ${DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(phone.pairedAt))} · connects when Stillday is open on it",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton(onClick = { confirm = phone }) { Text("Unpair") }
            }
        }
        Button(onClick = { lan.startPairing() }) { Text("Pair a phone") }
        state.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        if (state.port < 0) Text("Wi-Fi sync couldn't start on this PC.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }

    state.pairing?.let { code ->
        AlertDialog(onDismissRequest = lan::cancelPairing,
            title = { Text("Pair your phone") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("On your phone, open Stillday → Settings → Sync with your PC → Scan code.", style = MaterialTheme.typography.bodyMedium)
                    QrCode(code.encode(), Modifier.size(220.dp))
                    Text("Can't scan? Choose Type code on the phone and enter:", style = MaterialTheme.typography.bodySmall)
                    SelectionContainer { Text(code.typed(), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium) }
                    Text("Both devices must be on the same Wi-Fi. If Windows asks, allow Stillday on private networks.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            confirmButton = { TextButton(onClick = lan::cancelPairing) { Text("Cancel") } })
    }
    confirm?.let { phone ->
        AlertDialog(onDismissRequest = { confirm = null },
            title = { Text("Unpair this phone?") },
            text = { Text("Your planner stays on both devices. They keep syncing through Google Drive if it's connected.") },
            confirmButton = { TextButton(onClick = { lan.unpair(phone.deviceId); confirm = null }) { Text("Unpair") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } })
    }
}

/** Black on white with a quiet zone, whatever the theme, so phone cameras read it reliably. */
@Composable private fun QrCode(text: String, modifier: Modifier) {
    val matrix: BitMatrix = remember(text) {
        QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0,
            mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 4))
    }
    Canvas(modifier.background(Color.White)) {
        val cell = size.minDimension / matrix.width
        for (y in 0 until matrix.height) for (x in 0 until matrix.width) {
            if (matrix[x, y]) drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f))
        }
    }
}
