package dk.maarse.app

import kotlin.math.abs
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 100 synthetic devices in North Jutland: what the map draws at several zooms. */
class MapClusterTest {
    // Towns of North Jutland; the devices stand in small random groups round them (same numbers on every run).
    private val towns = listOf(57.0488 to 9.9217, 57.4407 to 10.5362, 57.4585 to 9.9826, 56.9573 to 8.6944, 56.6383 to 9.7954, 57.2668 to 9.9447, 57.1157 to 9.0046, 56.8031 to 9.5248)
    private val random = java.util.Random(7)
    private val places = List(100) { i ->
        val (lat, lon) = towns[i % towns.size]
        CarMap.Geo(lat + random.nextGaussian() * 0.02, lon + random.nextGaussian() * 0.035)
    }

    private val gap = 75f // 28 dp on a phone with density 2.7

    private fun pins(metresPerPixel: Double): List<MapCluster.Pin> {
        val view = CarMap.View(CarMap.Geo(57.0, 9.7), metresPerPixel, 540f, 900f)
        return places.mapIndexed { i, g -> MapCluster.Pin("n%03d".format(i), view.x(g.lon), view.y(g.lat)) }
    }

    private val zooms = listOf(600.0, 300.0, 150.0, 60.0, 20.0, 5.0, 1.0)

    @Test fun everyDeviceIsCountedOnceAndNothingIsDrawnAside() {
        for (mpp in zooms) {
            val pins = pins(mpp)
            val at = pins.associateBy { it.id }
            val markers = MapCluster.cluster(pins, gap)
            assertEquals("at $mpp", 100, markers.sumOf { it.ids.size })
            assertEquals("at $mpp", 100, markers.flatMap { it.ids }.toSet().size)
            var farthest = 0f
            for (m in markers) {
                val members = m.ids.map { at.getValue(it) }
                // A marker stands in the middle of its members; a single pin exactly at its place.
                assertEquals(members.map { it.x }.average().toFloat(), m.x, 0.5f)
                assertEquals(members.map { it.y }.average().toFloat(), m.y, 0.5f)
                for (p in members) farthest = maxOf(farthest, hypot(p.x - m.x, p.y - m.y))
            }
            println("mpp $mpp: ${markers.size} markers, biggest ${markers.maxOf { it.ids.size }}, farthest member ${"%.2f".format(farthest / gap)} pin widths")
            assertTrue("at $mpp: $farthest", farthest <= gap * MapCluster.REACH)
            // Two single pins never cover each other.
            val singles = markers.filter { it.ids.size == 1 }
            for (a in singles) for (b in singles) if (a !== b) assertTrue(abs(a.x - b.x) >= gap * 0.95f || abs(a.y - b.y) >= gap * 0.95f)
        }
    }

    @Test fun zoomingInSplitsTheBubbles() {
        val counts = zooms.map { MapCluster.cluster(pins(it), gap).size }
        assertTrue("$counts", counts.zipWithNext().all { (a, b) -> b >= a })
        assertTrue("$counts", counts.first() < 20 && counts.last() == 100)
    }

    /** Control: the rule used before (move a pin one width to the right until it covers nothing) does move them far. */
    @Test fun theOldRuleMovedPinsFarFromTheirPlaces() {
        val at = mutableListOf<Pair<Float, Float>>()
        var farthest = 0f
        for (p in pins(600.0).sortedBy { it.id }) {
            var x = p.x
            while (at.any { abs(it.first - x) < gap * 0.95f && abs(it.second - p.y) < gap * 0.95f }) x += gap
            at += x to p.y
            farthest = maxOf(farthest, x - p.x)
        }
        println("old rule: a pin moved ${"%.1f".format(farthest / gap)} pin widths (${(farthest * 600 / 1000).toInt()} km)")
        assertTrue(farthest > gap * 10)
    }

    @Test fun membersOfOnePlaceAreToldApartFromThoseAZoomSeparates() {
        val here = CarMap.Geo(57.0488, 9.9217)
        assertTrue(MapCluster.inseparable(listOf(here, here, CarMap.Geo(57.0488 + 0.0001, 9.9217)), gap))
        assertTrue(!MapCluster.inseparable(listOf(here, CarMap.Geo(57.0498, 9.9217)), gap))
        val (_, mpp) = MapCluster.fit(listOf(here, CarMap.Geo(57.0498, 9.9217)), 1080f, 1800f, 150f, 350f)
        assertTrue(mpp < 2.0 && 110.0 / mpp >= gap)
    }

    @Test fun theRingKeepsItsPinsApart() {
        for (n in 2..MapCluster.RING_MAX) {
            val ring = MapCluster.ring(n, gap)
            for (i in 0 until n) for (j in i + 1 until n) assertTrue(hypot(ring[i].first - ring[j].first, ring[i].second - ring[j].second) >= gap)
        }
    }
}
