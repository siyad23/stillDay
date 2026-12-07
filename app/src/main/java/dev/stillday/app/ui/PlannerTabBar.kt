package dev.stillday.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable internal fun PlannerTabBar(selected: String, select: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val largeText = LocalDensity.current.fontScale > 1.4f
    val tabs = listOf("Today" to Icons.Outlined.WbSunny, "Projects" to Icons.Outlined.FolderOpen,
        "University" to Icons.Outlined.School, "Life" to Icons.Outlined.Spa)
    Box(Modifier.fillMaxWidth().background(colors.background).navigationBarsPadding().padding(horizontal = 14.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center) {
        Surface(Modifier.widthIn(max = 520.dp).fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge,
            color = colors.surfaceContainer, border = BorderStroke(1.dp, colors.outlineVariant)) {
            Row(Modifier.selectableGroup().padding(4.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                tabs.forEach { (label, icon) ->
                    val current = selected == label
                    val text = if (largeText && label == "University") "Courses" else label
                    val ink = if (current) colors.onPrimary else colors.onSurfaceVariant
                    Column(Modifier.weight(1f).heightIn(min = 52.dp).clip(CircleShape)
                        .then(if (current) Modifier.background(colors.primary) else Modifier)
                        .selectable(current, role = Role.Tab, onClick = { select(label) })
                        .then(if (text != label) Modifier.semantics { contentDescription = label } else Modifier)
                        .padding(horizontal = 2.dp, vertical = 5.dp), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center) {
                        Icon(icon, null, Modifier.size(20.dp), tint = ink)
                        Text(text, style = MaterialTheme.typography.labelSmall, color = ink, maxLines = 1)
                    }
                }
            }
        }
    }
}
