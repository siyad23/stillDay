package dev.stillday.app.desktop

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class StartupTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun runKeyCommandQuotesThePathAndStartsInTheTray() {
        val exe = "C:\\Users\\Me\\AppData\\Local\\Stillday\\Stillday.exe"
        assertEquals("\"C:\\Users\\Me\\AppData\\Local\\Stillday\\Stillday.exe\" --background", StartWithWindows.command(exe))
        assertEquals("\"C:\\Program Files\\Stillday\\Stillday.exe\" --background", StartWithWindows.command("C:\\Program Files\\Stillday\\Stillday.exe"))
        assertTrue(runCatching { StartWithWindows.command("C:\\a\" --evil") }.isFailure)
        assertTrue(runCatching { StartWithWindows.command("") }.isFailure)
    }

    @Test fun runKeyValueIsRecognisedForThisLauncherOnly() {
        val exe = "C:\\Users\\Me\\AppData\\Local\\Stillday\\Stillday.exe"
        assertTrue(StartWithWindows.startsLauncher(StartWithWindows.command(exe), exe))
        assertTrue(StartWithWindows.startsLauncher("\"c:\\users\\me\\appdata\\local\\stillday\\STILLDAY.EXE\" --background", exe))
        assertFalse(StartWithWindows.startsLauncher("\"D:\\Old\\Stillday.exe\" --background", exe))
        assertFalse(StartWithWindows.startsLauncher(null, exe))
    }

    @Test fun aSecondLaunchAsksTheFirstToShowOrQuit() {
        val lock = File(folder.root, "instance.lock"); val port = File(folder.root, "instance.port")
        val received = LinkedBlockingQueue<String>()
        val first = SingleInstance.acquire(lock, port, SingleInstance.SHOW) { received += it }
        assertNotNull(first)
        assertNull(SingleInstance.acquire(lock, port, SingleInstance.SHOW) { fail("second instance must not start") })
        assertEquals(SingleInstance.SHOW, received.poll(5, TimeUnit.SECONDS))
        assertNull(SingleInstance.acquire(lock, port, null) {})
        assertNull(SingleInstance.acquire(lock, port, SingleInstance.QUIT) {})
        assertEquals(SingleInstance.QUIT, received.poll(5, TimeUnit.SECONDS))
        assertTrue("a background launch sends nothing", received.isEmpty())
        first!!.close()
        val next = SingleInstance.acquire(lock, port, SingleInstance.SHOW) {}
        assertNotNull("the lock is free once the first instance exits", next)
        next!!.close()
    }
}
