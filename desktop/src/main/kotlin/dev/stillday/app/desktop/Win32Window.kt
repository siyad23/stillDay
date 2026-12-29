package dev.stillday.app.desktop

import com.sun.jna.Native
import com.sun.jna.Platform
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.platform.win32.WinDef.LPARAM
import com.sun.jna.platform.win32.WinDef.LRESULT
import com.sun.jna.platform.win32.WinDef.RECT
import com.sun.jna.platform.win32.WinDef.WPARAM
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.ptr.IntByReference
import com.sun.jna.win32.StdCallLibrary
import com.sun.jna.win32.W32APIOptions
import java.awt.Frame
import java.awt.Window
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.util.WeakHashMap

/**
 * Native touches for the main window on Windows: the maximize button is removed, any attempt to maximize is undone, and
 * resizing keeps the phone shape through WM_SIZING (smooth, unlike correcting the size after the fact). The title bar is
 * painted in the app theme's colours.
 */
object Win32Window {
    private const val GWL_STYLE = -16
    private const val GWLP_WNDPROC = -4
    private const val WS_MAXIMIZEBOX = 0x00010000
    private const val WM_SIZING = 0x0214
    private const val WM_SYSCOMMAND = 0x0112
    private const val WM_GETMINMAXINFO = 0x0024
    private const val SC_MAXIMIZE = 0xF030
    private const val SWP_FLAGS = 0x0001 or 0x0002 or 0x0004 or 0x0010 or 0x0020 // NOSIZE NOMOVE NOZORDER NOACTIVATE FRAMECHANGED
    private const val DWMWA_USE_IMMERSIVE_DARK_MODE = 20
    private const val DWMWA_USE_IMMERSIVE_DARK_MODE_BEFORE_20H1 = 19
    private const val DWMWA_CAPTION_COLOR = 35
    private const val DWMWA_TEXT_COLOR = 36

    @Suppress("FunctionName")
    private interface User32Ext : StdCallLibrary {
        fun SetWindowLongPtrW(hWnd: HWND, index: Int, proc: WinUser.WindowProc): Pointer?
        fun CallWindowProcW(previous: Pointer, hWnd: HWND, msg: Int, wParam: WPARAM, lParam: LPARAM): LRESULT
        fun GetDpiForWindow(hWnd: HWND): Int
    }

    @Suppress("FunctionName")
    private interface Dwmapi : StdCallLibrary {
        fun DwmSetWindowAttribute(hWnd: HWND, attribute: Int, value: IntByReference, size: Int): Int
    }

    private val dwmapi: Dwmapi? by lazy {
        if (!Platform.isWindows()) null else runCatching { Native.load("dwmapi", Dwmapi::class.java) }.getOrNull()
    }

    /** The title bar colours last asked for, per window, so they can be applied again once the window is shown. */
    private data class FrameColors(val backgroundArgb: Int, val textArgb: Int)
    private val frameColors = WeakHashMap<Window, FrameColors>()

    private val user32Ext: User32Ext? by lazy {
        if (!Platform.isWindows()) null else runCatching { Native.load("user32", User32Ext::class.java, W32APIOptions.UNICODE_OPTIONS) }.getOrNull()
    }
    /** Kept reachable for as long as the window lives; a collected callback would crash the window procedure. */
    private val procedures = mutableListOf<WinUser.WindowProc>()

    /** Installs the restrictions on [window]. Does nothing off Windows or if a native call fails. */
    fun install(window: Window) {
        if (!Platform.isWindows()) return
        runCatching {
            val hwnd = HWND(Native.getComponentPointer(window))
            val style = User32.INSTANCE.GetWindowLong(hwnd, GWL_STYLE)
            User32.INSTANCE.SetWindowLong(hwnd, GWL_STYLE, style and WS_MAXIMIZEBOX.inv())
            User32.INSTANCE.SetWindowPos(hwnd, null, 0, 0, 0, 0, SWP_FLAGS)
            subclass(hwnd)
        }
        // A window started hidden (in the tray) has no native frame yet: paint the title bar when it first appears.
        window.addComponentListener(object : ComponentAdapter() {
            override fun componentShown(e: ComponentEvent) { applyFrameColors(window) }
        })
        applyFrameColors(window)
        if (window is Frame) window.addWindowStateListener { event ->
            if (event.newState and Frame.MAXIMIZED_BOTH != 0) window.extendedState = event.newState and Frame.MAXIMIZED_BOTH.inv()
        }
    }

    /**
     * Paints the title bar of [window] to match the app: [backgroundArgb] for the bar and [textArgb] for its title. A dark
     * background also switches the frame to dark mode, which turns the minimize and close buttons light. Windows 10 has
     * no caption colour, so there the bar is the system's dark or light one. Does nothing off Windows.
     */
    fun tintFrame(window: Window, backgroundArgb: Int, textArgb: Int) {
        if (!Platform.isWindows()) return
        frameColors[window] = FrameColors(backgroundArgb, textArgb)
        applyFrameColors(window)
    }

    private fun applyFrameColors(window: Window) {
        val colors = frameColors[window] ?: return
        val dwm = dwmapi ?: return
        if (!window.isDisplayable) return
        runCatching {
            val hwnd = HWND(Native.getComponentPointer(window) ?: return)
            val dark = IntByReference(if (isDark(colors.backgroundArgb)) 1 else 0)
            if (dwm.DwmSetWindowAttribute(hwnd, DWMWA_USE_IMMERSIVE_DARK_MODE, dark, 4) != 0)
                dwm.DwmSetWindowAttribute(hwnd, DWMWA_USE_IMMERSIVE_DARK_MODE_BEFORE_20H1, dark, 4)
            dwm.DwmSetWindowAttribute(hwnd, DWMWA_CAPTION_COLOR, IntByReference(colorRef(colors.backgroundArgb)), 4)
            dwm.DwmSetWindowAttribute(hwnd, DWMWA_TEXT_COLOR, IntByReference(colorRef(colors.textArgb)), 4)
            // The frame repaints on the next activation otherwise; this redraws it now, for a theme change while open.
            User32.INSTANCE.SetWindowPos(hwnd, null, 0, 0, 0, 0, SWP_FLAGS)
        }
    }

    /** Windows COLORREF, 0x00BBGGRR, from Compose/AWT ARGB. */
    internal fun colorRef(argb: Int): Int =
        ((argb shr 16) and 0xFF) or (((argb shr 8) and 0xFF) shl 8) or ((argb and 0xFF) shl 16)

    /** Relative luminance under 0.5, the same split the app uses for light and dark system bars. */
    internal fun isDark(argb: Int): Boolean {
        fun channel(shift: Int): Double {
            val c = ((argb shr shift) and 0xFF) / 255.0
            return if (c <= 0.03928) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0) <= 0.5
    }

    private fun subclass(hwnd: HWND) {
        val ext = user32Ext ?: return
        var previous: Pointer? = null
        val procedure = object : WinUser.WindowProc {
            override fun callback(hWnd: HWND, uMsg: Int, wParam: WPARAM, lParam: LPARAM): LRESULT {
                val prior = previous ?: return LRESULT(0)
                when (uMsg) {
                    WM_SYSCOMMAND -> if ((wParam.toLong().toInt() and 0xFFF0) == SC_MAXIMIZE) return LRESULT(0)
                    WM_SIZING -> runCatching { resize(hWnd, wParam.toInt(), Pointer(lParam.toLong())) }
                    WM_GETMINMAXINFO -> {
                        val result = ext.CallWindowProcW(prior, hWnd, uMsg, wParam, lParam)
                        runCatching { pinMaximized(hWnd, Pointer(lParam.toLong())) }
                        return result
                    }
                }
                return ext.CallWindowProcW(prior, hWnd, uMsg, wParam, lParam)
            }
        }
        procedures += procedure
        previous = ext.SetWindowLongPtrW(hwnd, GWLP_WNDPROC, procedure)
        if (previous == null) procedures -= procedure
    }

    /**
     * A maximize forced from outside (ShowWindow, Win+Up) would otherwise fill the screen for a moment before it is
     * undone. Making the "maximized" size and position the current ones keeps the window exactly where it is.
     */
    private fun pinMaximized(hwnd: HWND, info: Pointer) {
        val window = RECT()
        User32.INSTANCE.GetWindowRect(hwnd, window)
        val monitor = WinUser.MONITORINFO()
        User32.INSTANCE.GetMonitorInfo(User32.INSTANCE.MonitorFromWindow(hwnd, WinUser.MONITOR_DEFAULTTONEAREST), monitor)
        info.setInt(8, window.right - window.left); info.setInt(12, window.bottom - window.top)
        info.setInt(16, window.left - monitor.rcMonitor.left); info.setInt(20, window.top - monitor.rcMonitor.top)
    }

    private fun resize(hwnd: HWND, edge: Int, rectPointer: Pointer) {
        val window = RECT(); val client = RECT()
        User32.INSTANCE.GetWindowRect(hwnd, window)
        User32.INSTANCE.GetClientRect(hwnd, client)
        val frameWidth = (window.right - window.left) - (client.right - client.left)
        val frameHeight = (window.bottom - window.top) - (client.bottom - client.top)
        val scale = (runCatching { user32Ext?.GetDpiForWindow(hwnd) }.getOrNull()?.takeIf { it > 0 } ?: 96) / 96.0
        val proposed = WindowShape.Rect(rectPointer.getInt(0), rectPointer.getInt(4), rectPointer.getInt(8), rectPointer.getInt(12))
        val monitor = WinUser.MONITORINFO()
        User32.INSTANCE.GetMonitorInfo(User32.INSTANCE.MonitorFromWindow(hwnd, WinUser.MONITOR_DEFAULTTONEAREST), monitor)
        // The minimum applies to the whole window, as AWT's minimumSize does; the ratio applies to the content. Growing
        // stops at the screen's height so a wider drag cannot push the bottom off screen.
        val fixed = WindowShape.constrain(edge, proposed, frameWidth, frameHeight,
            (WindowShape.MIN_WIDTH * scale).toInt() - frameWidth, (WindowShape.MIN_HEIGHT * scale).toInt() - frameHeight,
            maxHeight = monitor.rcWork.bottom - monitor.rcWork.top)
        rectPointer.setInt(0, fixed.left); rectPointer.setInt(4, fixed.top); rectPointer.setInt(8, fixed.right); rectPointer.setInt(12, fixed.bottom)
    }
}
