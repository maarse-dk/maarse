package dk.maarse.app

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin

/**
 * Pins that would cover each other become one marker with a count, at the real centre of its members. No pin is
 * ever moved aside. The same rules are in the PC web client (the `<map-cluster>` block of index.html).
 */
object MapCluster {
    /** A pin where it belongs on screen. */
    data class Pin(val id: String, val x: Float, val y: Float)

    /** One pin ([ids] has one entry, at its own place) or a bubble at the middle of several. */
    data class Marker(val x: Float, val y: Float, val ids: List<String>)

    /**
     * Two bubbles are joined only when every member of the joined bubble stays within this many pin widths of its
     * middle.
     */
    const val REACH = 1.5f

    /** [gap] is the width of a pin: two pins closer than that, both ways, would cover each other. */
    fun cluster(pins: List<Pin>, gap: Float): List<Marker> {
        val near = gap * 0.95f
        /** Whether two pins would cover each other. */
        fun covers(a: Pin, b: Pin) = abs(a.x - b.x) < near && abs(a.y - b.y) < near
        // The most crowded places are gathered first; the order only depends on the pins' places among each other.
        val crowd = pins.associate { p -> p.id to pins.count { covers(p, it) } }
        val left = pins.sortedWith(compareByDescending<Pin> { crowd.getValue(it.id) }.thenBy { it.id }).toMutableList()
        /** The marker for a group of pins, at their average place. */
        fun middle(m: List<Pin>) = Marker(m.map { it.x }.average().toFloat(), m.map { it.y }.average().toFloat(), m.map { it.id })
        val groups = mutableListOf<List<Pin>>()
        while (left.isNotEmpty()) {
            val seed = left.first()
            val taken = left.filter { covers(seed, it) }
            left.removeAll(taken.toSet())
            groups += taken
        }
        // A bubble's middle can end up on top of a neighbour: join the two while every member stays close to the result.
        val markers = groups.map { middle(it) }.toMutableList()
        while (true) {
            var best: Triple<Int, Int, List<Pin>>? = null
            var bestAt = Float.MAX_VALUE
            for (i in markers.indices) for (j in i + 1 until markers.size) {
                val d = hypot(markers[i].x - markers[j].x, markers[i].y - markers[j].y)
                if (d >= near || d >= bestAt) continue
                val joined = groups[i] + groups[j]
                val m = middle(joined)
                if (joined.any { hypot(it.x - m.x, it.y - m.y) > gap * REACH }) continue
                best = Triple(i, j, joined); bestAt = d
            }
            val (i, j, joined) = best ?: return markers
            groups[i] = joined; markers[i] = middle(joined)
            groups.removeAt(j); markers.removeAt(j)
        }
    }

    /** The middle of the box round some places, and its width and height in metres. */
    fun box(places: List<CarMap.Geo>): Triple<CarMap.Geo, Double, Double> {
        val south = places.minOf { it.lat }; val north = places.maxOf { it.lat }
        val west = places.minOf { it.lon }; val east = places.maxOf { it.lon }
        val lat = (south + north) / 2
        return Triple(CarMap.Geo(lat, (west + east) / 2), (east - west) * 111_320.0 * cos(Math.toRadians(lat)), (north - south) * CarMap.METRES_PER_DEGREE_LAT)
    }

    /** True when the deepest zoom ([closest] metres per pixel) still cannot pull any two of the places apart. */
    fun inseparable(places: List<CarMap.Geo>, gap: Float, closest: Double = CarMap.CLOSEST): Boolean {
        val (_, w, h) = box(places)
        return max(w, h) / closest < gap * 0.95
    }

    /** The view that holds all the places in a [width] by [height] area, leaving [marginX] and [marginY] at each side. */
    fun fit(places: List<CarMap.Geo>, width: Float, height: Float, marginX: Float, marginY: Float): Pair<CarMap.Geo, Double> {
        val (centre, w, h) = box(places)
        val mpp = max(w / max(width - 2 * marginX, width / 3), h / max(height - 2 * marginY, height / 3))
        return centre to max(mpp, CarMap.CLOSEST)
    }

    /** Offsets for [n] pins standing in a ring round one place; the first is at the top. */
    fun ring(n: Int, gap: Float): List<Pair<Float, Float>> {
        val radius = max(gap * 1.5f, (n * gap * 1.25f / (2 * PI)).toFloat())
        return List(n) { i -> val a = 2 * PI * i / n - PI / 2; (radius * cos(a)).toFloat() to (radius * sin(a)).toFloat() }
    }

    /** A list opens instead of a ring above this many. */
    const val RING_MAX = 8
}
