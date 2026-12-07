package dev.stillday.app.ui

import android.app.UiModeManager
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

@Composable internal fun StudioGlassNavigation(tab: String, select: (String) -> Unit, navigate: (String) -> Unit,
    quickQuiz: () -> Unit, content: @Composable () -> Unit) {
    val background = rememberGraphicsLayer()
    var sourceOrigin by remember { mutableStateOf(Offset.Zero) }
    var menu by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val contrastService = remember(context) { context.getSystemService(UiModeManager::class.java) }
    val frost = Build.VERSION.SDK_INT >= 31 &&
        (Build.VERSION.SDK_INT < 34 || contrastService == null || contrastService.contrast < .5f)
    Box(Modifier.fillMaxSize().background(colors.background)) {
        Box(Modifier.matchParentSize().onGloballyPositioned { sourceOrigin = it.positionInRoot() }
            .drawWithContent {
                if (frost) {
                    background.record { this@drawWithContent.drawContent() }
                    drawLayer(background)
                } else drawContent()
            }) { content() }
        Row(Modifier.align(Alignment.BottomCenter).widthIn(max = 520.dp).fillMaxWidth()
            .padding(start = 14.dp, end = 14.dp, bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            GlassPill(background, sourceOrigin, frost, Modifier.weight(1f)) {
                Row(Modifier.fillMaxWidth().selectableGroup().padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(1.dp)) {
                    val tabs = listOf(
                        "Today" to Icons.Outlined.WbSunny, "Projects" to Icons.Outlined.FolderOpen,
                        "University" to Icons.Outlined.School, "Life" to Icons.Outlined.Spa)
                    for ((name, icon) in tabs) {
                        val chosen = name == tab
                        val interaction = remember { MutableInteractionSource() }
                        val pressed by interaction.collectIsPressedAsState()
                        val large = LocalDensity.current.fontScale > 1.3f
                        val tint = if (chosen) colors.primary else colors.onSurface
                        Column(Modifier.weight(1f).clip(CircleShape)
                            .background(if (chosen || pressed) colors.primary.copy(alpha = if (pressed) .24f else .15f) else Color.Transparent)
                            .selectable(chosen, interaction, null, role = Role.Tab, onClick = { select(name) })
                            .heightIn(min = 56.dp).padding(vertical = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                            Icon(icon, null, Modifier.size(21.dp), tint = tint)
                            Text(if (large && name == "University") "Courses" else name,
                                color = tint, style = MaterialTheme.typography.labelMedium, maxLines = 1)
                        }
                    }
                }
            }
            Box {
                GlassPill(background, sourceOrigin, frost, Modifier.size(54.dp)) {
                    IconButton(onClick = { menu = true }, modifier = Modifier.fillMaxSize()) {
                        Icon(Icons.Outlined.MoreHoriz, "More")
                    }
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    for ((name, icon) in listOf(
                        "Day plan" to Icons.Outlined.Schedule, "Calendar" to Icons.Outlined.CalendarMonth,
                        "Study" to Icons.Outlined.AutoStories, "Tasks" to Icons.Outlined.Checklist,
                        "Settings" to Icons.Outlined.Tune)) {
                        DropdownMenuItem(text = { Text(name) }, leadingIcon = { Icon(icon, null) },
                            onClick = { menu = false; navigate(name) })
                    }
                    DropdownMenuItem(text = { Text("Quick add quiz") }, leadingIcon = { Icon(Icons.Outlined.Add, null) },
                        onClick = { menu = false; quickQuiz() })
                }
            }
        }
    }
}

@Composable private fun GlassPill(source: GraphicsLayer, sourceOrigin: Offset, frost: Boolean,
    modifier: Modifier, content: @Composable BoxScope.() -> Unit) {
    var origin by remember { mutableStateOf(Offset.Zero) }
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < .5f
    val reflection = Brush.linearGradient(listOf(
        Color.White.copy(alpha = if (dark) .47f else .95f),
        Color.White.copy(alpha = .08f),
        if (dark) Color.White.copy(alpha = .22f) else colors.onSurface.copy(alpha = .16f)))
    val wash = if (dark) Color(0xFF29322D) else Color(0xFFFFFEF7)
    Box(modifier.shadow(9.dp, CircleShape, ambientColor = Color.Black.copy(alpha = .34f))
        .onGloballyPositioned { origin = it.positionInRoot() }.clip(CircleShape)
        .border(1.dp, reflection, CircleShape), contentAlignment = Alignment.Center) {
        if (frost) Canvas(Modifier.matchParentSize().graphicsLayer {
            renderEffect = BlurEffect(16.dp.toPx(), 16.dp.toPx(), TileMode.Clamp)
        }) {
            val shift = sourceOrigin - origin
            translate(shift.x, shift.y) { drawLayer(source) }
        }
        Box(Modifier.matchParentSize().background(wash.copy(alpha = if (!frost) .99f else if (dark) .76f else .63f)))
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(
            Color.White.copy(alpha = if (dark) .12f else .47f), Color.Transparent, colors.primary.copy(alpha = .05f)))))
        content()
    }
}
