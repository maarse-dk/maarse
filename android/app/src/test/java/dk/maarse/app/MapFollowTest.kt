package dk.maarse.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.tan

/**
 * Pins on the phone map are drawn by the app on top of a map view that draws on its own thread. These tests pin
 * down (1) the projection the pins use against an independent Web Mercator reference, and (2) which camera they are
 * placed with while the map is zooming, using the stall pattern measured on a Samsung A71 (2026-12-21).
 */
class MapFollowTest {
    private val density = 2.625f
    private val w = 1080f
    private val h = 1696f

    /** The map library's own definition: 512 map pixels per world at zoom 0, one map pixel is [density] screen pixels. */
    private fun reference(zoom: Double, centre: CarMap.Geo, at: CarMap.Geo): Pair<Double, Double> {
        val world = 512.0 * 2.0.pow(zoom) * density
        fun wx(lon: Double) = (lon + 180.0) / 360.0 * world
        fun wy(lat: Double): Double { val r = Math.toRadians(lat); return (1 - ln(tan(r) + 1 / cos(r)) / Math.PI) / 2 * world }
        return (w / 2 + wx(at.lon) - wx(centre.lon)) to (h / 2 + wy(at.lat) - wy(centre.lat))
    }

    private fun view(zoom: Double, centre: CarMap.Geo) =
        CarMap.View(centre, MapTiles.metresPerPixel(zoom, centre.lat, density), w / 2, h / 2)

    @Test fun pinsLieWhereTheMapLibraryPutsThemAtEveryZoomStep() {
        val centre = CarMap.Geo(56.1, 10.4)
        val pins = listOf(CarMap.Geo(56.1, 10.4), CarMap.Geo(56.12, 10.4), CarMap.Geo(56.08, 10.43), CarMap.Geo(56.101, 10.397))
        var zoom = 11.0
        repeat(40) {
            val v = view(zoom, centre)
            for (p in pins) {
                val (rx, ry) = reference(zoom, centre, p)
                assertEquals("x at z=$zoom", rx, v.x(p.lon).toDouble(), 0.05)
                assertEquals("y at z=$zoom", ry, v.y(p.lat).toDouble(), 0.05)
            }
            zoom += 0.1
        }
    }

    /** A pinch or double tap changes the zoom around a fixed point; the pins must follow the centre the map reports. */
    @Test fun pinsFollowAPannedAndZoomedCamera() {
        var centre = CarMap.Geo(56.1, 10.4)
        val pin = CarMap.Geo(56.11, 10.42)
        var zoom = 12.0
        repeat(30) { step ->
            zoom += 0.05; centre = CarMap.Geo(centre.lat + 0.0007, centre.lon - 0.001 * (step % 3))
            val (rx, ry) = reference(zoom, centre, pin)
            val v = view(zoom, centre)
            assertEquals(rx, v.x(pin.lon).toDouble(), 0.05); assertEquals(ry, v.y(pin.lat).toDouble(), 0.05)
        }
    }

    /**
     * What the map has on screen at each 16 ms tick of a double-tap zoom, with the measured stall: the map showed the
     * camera asked for at ticks 0, 4 and 8 only (the render thread was busy in between), and the idle call came at 10.
     */
    private val asked = (0..10).map { view(12.0 + it * 0.1, CarMap.Geo(56.1, 10.4)) }
    private val mapDraws = mapOf(0 to 0, 1 to 0, 2 to 0, 3 to 0, 4 to 4, 5 to 4, 6 to 4, 7 to 4, 8 to 8, 9 to 8, 10 to 10)
    private val finishedFrames = setOf(0, 4, 8, 10)
    private val pin = CarMap.Geo(56.108, 10.412)

    private fun skew(tick: Int, drawnWith: CarMap.View): Double {
        val onMap = asked[mapDraws.getValue(tick)]
        return abs(drawnWith.y(pin.lat) - onMap.y(pin.lat)).toDouble().coerceAtLeast(abs(drawnWith.x(pin.lon) - onMap.x(pin.lon)).toDouble())
    }

    @Test fun pinsTakeTheCameraOfTheLastFinishedFrame() {
        val follow = CameraFollow<CarMap.View>()
        var worst = 0.0
        for (tick in 0..10) {
            follow.ask(asked[tick])
            val drawn = if (tick == 10) follow.settled(asked[tick]) else if (tick in finishedFrames) follow.frameFinished() else follow.shown
            // Before the first frame nothing is drawn; afterwards the pins match the picture to within the one
            // frame it takes the finished-frame call to reach the main thread.
            if (drawn != null && tick > 0) worst = maxOf(worst, skew(tick, drawn))
        }
        assertTrue("pins ran $worst px away from the map", worst < 20.0)
    }

    /** Negative control: placing the pins with every asked camera (the old behaviour) runs ahead by far more. */
    @Test fun placingPinsWithTheAskedCameraRunsAhead() {
        var worst = 0.0
        for (tick in 1..9) worst = maxOf(worst, skew(tick, asked[tick]))
        assertTrue("the old way should be off by over 20 px, was $worst", worst > 20.0)
    }

    @Test fun nothingIsDrawnBeforeTheMapHasShownAFrame() {
        val follow = CameraFollow<CarMap.View>()
        assertNull(follow.shown)
        assertNull(follow.frameFinished())
        follow.ask(asked[0])
        assertNull(follow.shown)
        assertNotNull(follow.frameFinished())
    }
}
