package dev.stillday.app.desktop

import kotlinx.serialization.Serializable
import kotlin.math.roundToInt

/**
 * The phone-shaped window: it opens at 412×892 dp and keeps the content near a 9:19.5 aspect ratio while resizing.
 * A small band around the ratio lets a drag along one edge feel free instead of snapping.
 */
object WindowShape {
    const val DEFAULT_WIDTH = 412
    const val DEFAULT_HEIGHT = 892
    const val MIN_WIDTH = 360
    const val MIN_HEIGHT = 720
    /** Height divided by width of a 9:19.5 phone. */
    const val RATIO = 19.5 / 9
    const val MIN_RATIO = RATIO * 0.92
    const val MAX_RATIO = RATIO * 1.08

    /** Win32 WMSZ_* values: which edge or corner of the window is being dragged. */
    const val LEFT = 1; const val RIGHT = 2; const val TOP = 3; const val TOP_LEFT = 4; const val TOP_RIGHT = 5
    const val BOTTOM = 6; const val BOTTOM_LEFT = 7; const val BOTTOM_RIGHT = 8

    data class Rect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width get() = right - left
        val height get() = bottom - top
    }

    /**
     * Adjusts a window rectangle proposed during a drag (all in pixels, frame included). [frameWidth] and [frameHeight]
     * are the non-client sizes (borders and title bar); [minWidth]/[minHeight] are the smallest content size and
     * [maxHeight] the tallest whole window (the screen's work area). Dragging a side edge moves the height to follow,
     * dragging the top or bottom moves the width; the edge opposite the drag stays put.
     */
    fun constrain(edge: Int, rect: Rect, frameWidth: Int, frameHeight: Int, minWidth: Int, minHeight: Int,
        maxHeight: Int = Int.MAX_VALUE): Rect {
        val tallest = maxOf(minHeight, maxHeight - frameHeight)
        var width = (rect.width - frameWidth).coerceAtLeast(minWidth)
        var height = (rect.height - frameHeight).coerceIn(minHeight, tallest)
        val widthLed = edge in setOf(LEFT, RIGHT, TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT)
        if (widthLed) {
            height = height.coerceIn((width * MIN_RATIO).roundToInt(), (width * MAX_RATIO).roundToInt()).coerceIn(minHeight, tallest)
            width = width.coerceAtMost((height / MIN_RATIO).roundToInt()).coerceAtLeast(minWidth)
        } else {
            width = width.coerceIn((height / MAX_RATIO).roundToInt(), (height / MIN_RATIO).roundToInt()).coerceAtLeast(minWidth)
            height = height.coerceAtMost((width * MAX_RATIO).roundToInt()).coerceAtLeast(minHeight)
        }
        val outerWidth = width + frameWidth
        val outerHeight = height + frameHeight
        val left = if (edge in setOf(LEFT, TOP_LEFT, BOTTOM_LEFT)) rect.right - outerWidth else rect.left
        val top = if (edge in setOf(TOP, TOP_LEFT, TOP_RIGHT)) rect.bottom - outerHeight else rect.top
        return Rect(left, top, left + outerWidth, top + outerHeight)
    }

    /** Brings a saved or requested content size (dp) back into the phone shape and onto a screen [maxHeight] tall. */
    fun fit(width: Int, height: Int, maxHeight: Int = Int.MAX_VALUE): Pair<Int, Int> {
        val h = height.coerceIn(MIN_HEIGHT, maxOf(MIN_HEIGHT, maxHeight))
        val w = width.coerceIn((h / MAX_RATIO).roundToInt(), (h / MIN_RATIO).roundToInt()).coerceAtLeast(MIN_WIDTH)
        return w to h
    }
}

/** Window size and position remembered between runs, in dp. */
@Serializable data class SavedWindow(val x: Int, val y: Int, val width: Int, val height: Int)
