package dev.stillday.app.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.*
import androidx.compose.ui.awt.ComposeWindow
import dev.stillday.app.data.plannerJson
import dev.stillday.app.ui.LocalPlatformServices
import dev.stillday.app.ui.LocalWindowFrameTint
import dev.stillday.app.ui.PlannerApp
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.serialization.encodeToString
import java.awt.Dimension
import java.awt.GraphicsEnvironment
import java.awt.Rectangle
import java.util.concurrent.atomic.AtomicReference
import javax.imageio.ImageIO
import kotlin.system.exitProcess

/** A reminder that was just shown, so clicking the notification can open its screen. */
private data class Shown(val notice: ReminderNotice, val at: Long)

@OptIn(ExperimentalComposeUiApi::class, FlowPreview::class)
fun main(args: Array<String>) {
    val background = StartWithWindows.BACKGROUND_FLAG in args
    // --quit stops a running Stillday (for scripts and installers); a plain launch brings the running one forward.
    val quitRequest = "--quit" in args
    val storage = DesktopStorage(DesktopPaths.defaultRoot())
    val requests = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val request = when { quitRequest -> SingleInstance.QUIT; background -> null; else -> SingleInstance.SHOW }
    val instance = SingleInstance.acquire(storage.instanceLock, storage.instancePort, request) { requests.tryEmit(it) }
        ?: exitProcess(0)
    if (quitRequest) { instance.close(); exitProcess(0) }

    val trayState = TrayState()
    val lastShown = AtomicReference<Shown?>(null)
    val app = DesktopApp(storage) { notice ->
        lastShown.set(Shown(notice, System.currentTimeMillis()))
        trayState.sendNotification(Notification(notice.title, notice.body, Notification.Type.None))
    }
    app.start()
    val controller = app.controller
    val drive = app.drive
    val icon = BitmapPainter(ImageIO.read(object {}.javaClass.getResource("/stillday.png")).toComposeImageBitmap())
    val back = BackDispatcher()
    val saved = runCatching { plannerJson.decodeFromString<SavedWindow>(storage.window.readText()) }.getOrNull()

    application(exitProcessOnExit = true) {
        var visible by remember { mutableStateOf(!background) }
        var route by remember { mutableStateOf<String?>(null) }
        var routeRequest by remember { mutableIntStateOf(0) }
        var frame by remember { mutableStateOf<ComposeWindow?>(null) }
        val (startSize, startPosition) = remember { initialBounds(saved) }
        val windowState = rememberWindowState(placement = WindowPlacement.Floating, size = startSize, position = startPosition)
        fun show(target: String? = null) {
            visible = true
            if (target != null) { route = target; routeRequest++ }
            windowState.isMinimized = false
            frame?.let { it.toFront(); it.requestFocus() }
        }
        fun quit() {
            saveWindow(storage, windowState)
            app.stop()
            instance.close()
            exitApplication()
        }
        LaunchedEffect(Unit) { requests.collect { if (it == SingleInstance.QUIT) quit() else show() } }
        // Ops checks the sheets less often while the window is hidden in the tray.
        LaunchedEffect(visible) { app.windowVisible = visible }

        Tray(icon = icon, state = trayState, tooltip = "Stillday", onAction = {
            // Windows reports a click on a notification balloon the same way as a double-click on the icon.
            val recent = lastShown.getAndSet(null)?.takeIf { System.currentTimeMillis() - it.at < 10 * 60_000 }
            show(recent?.notice?.route)
        }, menu = {
            Item("Open Stillday", onClick = { show() })
            Separator()
            Item("Quit", onClick = { quit() })
        })

        Window(onCloseRequest = { saveWindow(storage, windowState); visible = false }, state = windowState, visible = visible, title = "Stillday",
            icon = icon, resizable = true, onPreviewKeyEvent = { event ->
                event.key == Key.Escape && event.type == KeyEventType.KeyDown && back.back()
            }) {
            LaunchedEffect(Unit) {
                frame = window
                window.minimumSize = Dimension(WindowShape.MIN_WIDTH, WindowShape.MIN_HEIGHT)
                Win32Window.install(window)
            }
            // Never maximized or full screen, whatever asked for it.
            LaunchedEffect(windowState) {
                snapshotFlow { windowState.placement }.collect { if (it != WindowPlacement.Floating) windowState.placement = WindowPlacement.Floating }
            }
            LaunchedEffect(windowState) {
                snapshotFlow { windowState.size to windowState.position }.debounce(1000).collect { saveWindow(storage, windowState) }
            }
            val services = remember { DesktopPlatformServices(controller, drive, back, app.lan, app.updater, ::quit, app.ops) { frame } }
            val composeWindow = window
            val tintFrame = remember(composeWindow) {
                { background: androidx.compose.ui.graphics.Color, content: androidx.compose.ui.graphics.Color ->
                    Win32Window.tintFrame(composeWindow, background.toArgb(), content.toArgb())
                }
            }
            CompositionLocalProvider(LocalPlatformServices provides services, LocalWindowFrameTint provides tintFrame) {
                Box(Modifier.fillMaxSize().onPointerEvent(PointerEventType.Press, PointerEventPass.Initial) { event ->
                    if (event.button == PointerButton.Back && back.back()) event.changes.forEach { it.consume() }
                }) {
                    // A notification click opens its screen by starting the planner there, like a widget tap on Android.
                    key(routeRequest) { PlannerApp(controller, initialRoute = route) }
                }
            }
        }
    }
}

private fun screens(): List<Rectangle> = runCatching {
    GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.map { device ->
        val config = device.defaultConfiguration
        val insets = java.awt.Toolkit.getDefaultToolkit().getScreenInsets(config)
        val b = config.bounds
        Rectangle(b.x + insets.left, b.y + insets.top, b.width - insets.left - insets.right, b.height - insets.top - insets.bottom)
    }
}.getOrDefault(emptyList())

/** The saved size and place if they still fit a connected screen; otherwise the phone size, centred. */
private fun initialBounds(saved: SavedWindow?): Pair<DpSize, WindowPosition> {
    val all = screens()
    val screen = saved?.let { s -> all.firstOrNull { it.contains(s.x + 60, s.y + 20) } }
    val (w, h) = WindowShape.fit(saved?.width ?: WindowShape.DEFAULT_WIDTH, saved?.height ?: WindowShape.DEFAULT_HEIGHT,
        (screen ?: all.firstOrNull())?.height ?: Int.MAX_VALUE)
    if (saved == null || screen == null) return DpSize(w.dp, h.dp) to WindowPosition(androidx.compose.ui.Alignment.Center)
    val x = saved.x.coerceIn(screen.x, maxOf(screen.x, screen.x + screen.width - w))
    val y = saved.y.coerceIn(screen.y, maxOf(screen.y, screen.y + screen.height - h))
    return DpSize(w.dp, h.dp) to WindowPosition(x.dp, y.dp)
}

private fun saveWindow(storage: DesktopStorage, state: WindowState) {
    val position = state.position
    if (state.isMinimized || !position.isSpecified) return
    runCatching {
        dev.stillday.app.data.AtomicTextFile(storage.window).write(plannerJson.encodeToString(
            SavedWindow(position.x.value.toInt(), position.y.value.toInt(), state.size.width.value.toInt(), state.size.height.value.toInt())))
    }
}
