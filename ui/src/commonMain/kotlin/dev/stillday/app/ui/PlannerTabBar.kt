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
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp

/** Shorter names used when a tab's label doesn't fit its share of the bar (large text or a narrow screen). */
private val shortLabels = mapOf("University" to "Courses")

/**
 * The label a tab shows in [available] px: its name, else its short name, both measured by [width]. The returned scale
 * (at most 1) shrinks the text only when even the short name doesn't fit, so no label is ever cut off.
 */
fun tabLabel(label: String, available: Float, width: (String) -> Float): Pair<String, Float> {
    val full = width(label)
    if (full <= available) return label to 1f
    val short = shortLabels[label] ?: label
    val shortWidth = width(short)
    return short to if (shortWidth <= available) 1f else (available / shortWidth).coerceIn(0.6f, 1f)
}

@Composable fun PlannerTabBar(selected: String, select: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val tabs = listOf("Today" to Icons.Outlined.WbSunny, "Projects" to Icons.Outlined.FolderOpen,
        "University" to Icons.Outlined.School, "Life" to Icons.Outlined.Spa, "Ops" to Icons.Outlined.Work)
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelSmall
    Box(Modifier.fillMaxWidth().background(colors.background).navigationBarsPadding().padding(horizontal = 14.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center) {
        Surface(Modifier.widthIn(max = 560.dp).fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge,
            color = colors.surfaceContainer, border = BorderStroke(1.dp, colors.outlineVariant)) {
            BoxWithConstraints {
                val density = LocalDensity.current
                // Each tab's share of the row, less the 4 dp row padding, 2 dp gaps and 2 dp side padding of a tab.
                val available = with(density) { ((maxWidth - 8.dp - 2.dp * (tabs.size - 1)) / tabs.size - 4.dp).toPx() }
                Row(Modifier.selectableGroup().padding(4.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    tabs.forEach { (label, icon) ->
                        val current = selected == label
                        val (text, scale) = tabLabel(label, available) { measurer.measure(it, style, maxLines = 1).size.width.toFloat() }
                        val ink = if (current) colors.onPrimary else colors.onSurfaceVariant
                        Column(Modifier.weight(1f).heightIn(min = 52.dp).clip(CircleShape)
                            .then(if (current) Modifier.background(colors.primary) else Modifier)
                            .selectable(current, role = Role.Tab, onClick = { select(label) })
                            .then(if (text != label) Modifier.semantics { contentDescription = label } else Modifier)
                            .padding(horizontal = 2.dp, vertical = 5.dp), horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center) {
                            Icon(icon, null, Modifier.size(20.dp), tint = ink)
                            Text(text, style = if (scale < 1f) style.copy(fontSize = style.fontSize * scale) else style,
                                color = ink, maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
        }
    }
}
