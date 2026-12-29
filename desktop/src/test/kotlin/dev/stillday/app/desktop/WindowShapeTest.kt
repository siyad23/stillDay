package dev.stillday.app.desktop

import dev.stillday.app.desktop.WindowShape.Rect
import org.junit.Assert.*
import org.junit.Test

class WindowShapeTest {
    private val frameW = 16
    private val frameH = 39
    private fun ratio(r: Rect) = (r.height - frameH).toDouble() / (r.width - frameW)
    private fun inBand(r: Rect) = ratio(r) in (WindowShape.MIN_RATIO - 0.01)..(WindowShape.MAX_RATIO + 0.01)
    private fun constrain(edge: Int, r: Rect) = WindowShape.constrain(edge, r, frameW, frameH, 360, 720)

    @Test fun defaultSizeIsAPhoneShape() {
        assertEquals(412, WindowShape.DEFAULT_WIDTH); assertEquals(892, WindowShape.DEFAULT_HEIGHT)
        assertTrue((892.0 / 412) in WindowShape.MIN_RATIO..WindowShape.MAX_RATIO)
    }

    @Test fun wideningFromTheRightEdgeGrowsTheHeightDownwards() {
        val start = Rect(100, 50, 100 + 412 + frameW, 50 + 892 + frameH)
        val result = constrain(WindowShape.RIGHT, start.copy(right = start.right + 300))
        assertTrue(inBand(result))
        assertEquals(start.left, result.left); assertEquals(start.top, result.top)
        assertEquals(712 + frameW, result.width)
        assertTrue(result.height > start.height)
    }

    @Test fun draggingTheLeftEdgeKeepsTheRightEdgeFixed() {
        val start = Rect(500, 50, 500 + 412 + frameW, 50 + 892 + frameH)
        val result = constrain(WindowShape.LEFT, start.copy(left = start.left - 200))
        assertEquals(start.right, result.right)
        assertTrue(inBand(result))
    }

    @Test fun draggingTheTopEdgeChangesTheWidthAndKeepsTheBottom() {
        val start = Rect(100, 300, 100 + 412 + frameW, 300 + 892 + frameH)
        val result = constrain(WindowShape.TOP, start.copy(top = start.top - 250))
        assertEquals(start.bottom, result.bottom); assertEquals(start.left, result.left)
        assertEquals(892 + 250 + frameH, result.height)
        assertTrue(inBand(result))
        // A drag inside the band is left alone.
        val small = start.copy(bottom = start.bottom + 20)
        assertEquals(small, constrain(WindowShape.BOTTOM, small))
    }

    @Test fun cornerDragCannotProduceALandscapeWindow() {
        val start = Rect(0, 0, 412 + frameW, 892 + frameH)
        val result = constrain(WindowShape.BOTTOM_RIGHT, start.copy(right = 1600, bottom = 900))
        assertTrue(result.height > result.width)
        assertTrue(inBand(result))
    }

    @Test fun wideningStopsAtTheScreenHeight() {
        val start = Rect(100, 50, 100 + 412 + frameW, 50 + 892 + frameH)
        val result = WindowShape.constrain(WindowShape.RIGHT, start.copy(right = start.right + 400), frameW, frameH, 360, 720, maxHeight = 1040)
        assertEquals(1040, result.height)
        assertTrue(inBand(result))
        assertTrue(result.width < 412 + 400 + frameW)
    }

    @Test fun neverSmallerThanTheMinimum() {
        val start = Rect(0, 0, 412 + frameW, 892 + frameH)
        val result = constrain(WindowShape.BOTTOM_RIGHT, start.copy(right = 100, bottom = 100))
        assertTrue(result.width - frameW >= 360); assertTrue(result.height - frameH >= 720)
    }

    @Test fun savedSizesAreBroughtBackIntoShape() {
        assertEquals(412 to 892, WindowShape.fit(412, 892))
        val (w, h) = WindowShape.fit(1200, 900)
        assertEquals(900, h); assertTrue(h.toDouble() / w >= WindowShape.MIN_RATIO - 0.01)
        assertEquals(720, WindowShape.fit(200, 300).second)
        assertTrue(WindowShape.fit(200, 300).first >= WindowShape.MIN_WIDTH)
        assertEquals(1000, WindowShape.fit(412, 1300, maxHeight = 1000).second)
    }
}
