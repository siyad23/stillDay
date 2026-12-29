package dev.stillday.app.desktop

import com.sun.jna.Platform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.Frame
import java.awt.Rectangle
import java.awt.Robot
import java.awt.Toolkit
import javax.swing.SwingUtilities

class Win32WindowTest {
    @Test fun colorRefSwapsRedAndBlue() {
        assertEquals(0x00332211, Win32Window.colorRef(0xFF112233.toInt()))
        assertEquals(0, Win32Window.colorRef(0xFF000000.toInt()))
        assertEquals(0x00FFFFFF, Win32Window.colorRef(-1))
    }

    @Test fun themeBackgroundsSortIntoDarkAndLight() {
        // AMOLED, Charcoal and Midnight are dark; Sand and Paper are light (backgrounds from Theme.kt).
        listOf(0xFF000000, 0xFF151917, 0xFF12171E).forEach { assertTrue(Win32Window.isDark(it.toInt())) }
        listOf(0xFFF7F3EB, 0xFFF8F9F5).forEach { assertFalse(Win32Window.isDark(it.toInt())) }
    }

    /**
     * Opens a real window for a moment and reads the title bar's pixels. Shows on screen, so it runs only when
     * STILLDAY_WINDOW_CHECK is set (Windows 11 needed for the caption colour).
     */
    @Test fun titleBarTakesTheThemeColour() {
        assumeTrue(Platform.isWindows() && System.getenv("STILLDAY_WINDOW_CHECK") != null)
        val frame = Frame("Stillday frame check")
        try {
            SwingUtilities.invokeAndWait {
                frame.setBounds(200, 200, 420, 300)
                frame.isAlwaysOnTop = true
                frame.isVisible = true
                frame.toFront()
                Win32Window.install(frame)
                Win32Window.tintFrame(frame, 0xFF000000.toInt(), 0xFFF5F4F0.toInt())
            }
            Thread.sleep(800)
            val robot = Robot()
            var bounds = Rectangle(); var insetTop = 0
            SwingUtilities.invokeAndWait { bounds = frame.bounds; insetTop = frame.insets.top }
            // Sample the middle of the caption, right of the title text and left of the buttons.
            val scale = Toolkit.getDefaultToolkit().screenResolution / 96.0
            val y = bounds.y + insetTop / 2
            System.getenv("STILLDAY_WINDOW_SHOT")?.let { path ->
                javax.imageio.ImageIO.write(robot.createScreenCapture(Rectangle(bounds.x - 10, bounds.y - 10, bounds.width + 20, 90)), "png", java.io.File(path))
            }
            val samples = listOf(0.55, 0.6, 0.65).map { robot.getPixelColor((bounds.x + bounds.width * it).toInt(), y) }
            println("scale=$scale bounds=$bounds insetTop=$insetTop caption=${samples.map { "#%06X".format(it.rgb and 0xFFFFFF) }}")
            samples.forEach { assertTrue("caption pixel ${"#%06X".format(it.rgb and 0xFFFFFF)} is not black", it.red + it.green + it.blue < 30) }
        } finally {
            SwingUtilities.invokeAndWait { frame.dispose() }
        }
    }
}
