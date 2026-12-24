package dk.maarse.app

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The zoom and pan rules of a zoomable game board (Tilewords), as pure functions so they can be tested without a screen.
 * The web client has the same rules in gmZoomable (maarse-client/index.html).
 *
 * The board is a square of [side] pixels at zoom 1 ("fit": the whole board is visible) inside a viewport of
 * [viewW] x [viewH] pixels. A pan is where the board's top-left corner is, relative to the viewport's top-left corner.
 */
object BoardZoom {
    /** The most a board is zoomed in, compared with fit. */
    const val MAX_ZOOM = 3f

    /** A square this big (in dp) is comfortable to hit; below it a tap zooms in first. */
    const val COMFORT_DP = 28f

    /** The square size (in dp) a board opens at when the whole board would be too small. */
    const val START_DP = 34f

    /** The side of the board at fit: the viewport's smaller side. */
    fun fitSide(viewW: Float, viewH: Float) = min(viewW, viewH)

    /** One axis of the pan: kept inside the viewport, or centred when the board is smaller than the viewport. */
    fun clampAxis(pan: Float, view: Float, content: Float): Float =
        if (content <= view) (view - content) / 2f else pan.coerceIn(view - content, 0f)

    /** The pan kept inside the viewport on both axes. */
    fun clampPan(pan: Pair<Float, Float>, viewW: Float, viewH: Float, side: Float, zoom: Float) =
        clampAxis(pan.first, viewW, side * zoom) to clampAxis(pan.second, viewH, side * zoom)

    /** The zoom a board opens at: fit when its squares are comfortable, otherwise zoomed in until they are [startPx] big. */
    fun startZoom(cellFitPx: Float, comfortPx: Float, startPx: Float): Float =
        if (cellFitPx <= 0f || cellFitPx >= comfortPx) 1f else (startPx / cellFitPx).coerceIn(1f, MAX_ZOOM)

    /**
     * The zoom a double tap or a tap on a small square goes to: [start] raised to at least [minZoom], then capped at
     * [MAX_ZOOM].
     */
    fun zoomedLevel(start: Float, minZoom: Float = 2f) = max(start, minZoom).coerceAtMost(MAX_ZOOM)

    /** A double tap: back to fit when zoomed in, else to [level]. */
    fun toggleTarget(zoom: Float, level: Float) = if (zoom > 1.05f) 1f else level

    /** The pan that puts the board point (fx, fy) (fractions 0..1 of the board) in the middle of the viewport. */
    fun panCentring(fx: Float, fy: Float, viewW: Float, viewH: Float, side: Float, zoom: Float) =
        clampPan((viewW / 2f - fx * side * zoom) to (viewH / 2f - fy * side * zoom), viewW, viewH, side, zoom)

    /** The pan that keeps the board point under ([atX], [atY]) (viewport pixels) where it is while the zoom changes. */
    fun panForZoom(pan: Pair<Float, Float>, zoom: Float, newZoom: Float, atX: Float, atY: Float, viewW: Float, viewH: Float, side: Float): Pair<Float, Float> {
        val k = newZoom / zoom
        return clampPan(((pan.first - atX) * k + atX) to ((pan.second - atY) * k + atY), viewW, viewH, side, newZoom)
    }

    /** The middle of the squares in [cells] (bounding box) as fractions of an n x n board; the middle of the board when there are none. */
    fun focusOf(cells: Collection<Int>, n: Int): Pair<Float, Float> {
        if (cells.isEmpty() || n <= 0) return 0.5f to 0.5f
        val cols = cells.map { it % n }
        val rows = cells.map { it / n }
        return ((cols.min() + cols.max() + 1) / 2f / n) to ((rows.min() + rows.max() + 1) / 2f / n)
    }

    /** How fast (pixels per second) the board moves while a dragged tile is near the viewport edge; 0 in the middle. Positive moves the board right/down. */
    fun edgeSpeed(p: Float, low: Float, high: Float, edge: Float, maxSpeed: Float): Float {
        if (edge <= 0f) return 0f
        if (p < low + edge) return maxSpeed * ((low + edge - p) / edge).coerceIn(0f, 1f)
        if (p > high - edge) return -maxSpeed * ((p - (high - edge)) / edge).coerceIn(0f, 1f)
        return 0f
    }

    /**
     * True when a square at this zoom is more than half a pixel under [comfortPx] and the zoom is still more than
     * 0.01 below [MAX_ZOOM].
     */
    fun tooSmall(cellFitPx: Float, zoom: Float, comfortPx: Float) = cellFitPx * zoom < comfortPx - 0.5f && zoom < MAX_ZOOM - 0.01f

    /** True when the board point (fx, fy) is inside the viewport at this zoom and pan. */
    fun visible(fx: Float, fy: Float, pan: Pair<Float, Float>, viewW: Float, viewH: Float, side: Float, zoom: Float): Boolean {
        val x = pan.first + fx * side * zoom
        val y = pan.second + fy * side * zoom
        return x >= 0f && y >= 0f && x <= viewW && y <= viewH
    }

    /** The value a fraction [t] of the way from [a] to [b]. */
    fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

    /** True when two zooms are the same for all practical purposes. */
    fun same(a: Float, b: Float) = abs(a - b) < 0.01f
}
