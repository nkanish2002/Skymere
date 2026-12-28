package com.biplov.skymere

import com.biplov.skymere.map.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.sinh

class MapGeoTest {
    private val mumbai = LatLon(19.0760, 72.8777)
    private val leh = LatLon(34.1526, 77.5771)
    private val tromso = LatLon(69.6492, 18.9553)

    /** The tile table for three cities far apart: one south, one high, one past the Arctic Circle. */
    @Test fun knownCitiesLandOnKnownTiles() {
        val zooms = listOf(0, 1, 2, 4, 8, 12, 16)
        val mumbaiTiles = listOf(TileXY(0, 0), TileXY(1, 0), TileXY(2, 1), TileXY(11, 7), TileXY(179, 114), TileXY(2877, 1826), TileXY(46034, 29229))
        val lehTiles = listOf(TileXY(0, 0), TileXY(1, 0), TileXY(2, 1), TileXY(11, 6), TileXY(183, 102), TileXY(2930, 1634), TileXY(46890, 26146))
        val tromsoTiles = listOf(TileXY(0, 0), TileXY(1, 0), TileXY(2, 0), TileXY(8, 3), TileXY(141, 58), TileXY(2263, 928), TileXY(36218, 14852))
        zooms.forEachIndexed { k, z ->
            assertEquals("Mumbai at zoom $z", mumbaiTiles[k], Geo.tileOf(mumbai.lat, mumbai.lon, z))
            assertEquals("Leh at zoom $z", lehTiles[k], Geo.tileOf(leh.lat, leh.lon, z))
            assertEquals("Tromso at zoom $z", tromsoTiles[k], Geo.tileOf(tromso.lat, tromso.lon, z))
        }
    }

    /** Project and back at every zoom, so the two ways agree where the tiles are checked. */
    @Test fun projectionAndBackAgreeForEveryZoom() {
        for (p in listOf(mumbai, leh, tromso)) for (z in 0..16) {
            val t = Geo.project(p.lat, p.lon, z)
            val back = Geo.unproject(t.x, t.y, z)
            assertEquals("${p.lat},${p.lon} at zoom $z", p.lat, back.lat, 1e-6)
            assertEquals(p.lon, back.lon, 1e-6)
        }
    }

    /** The anchors the formulas are built on: the middle, the seam, and the two ends of the projection. */
    @Test fun anchorsSitWhereTheFormulasSay() {
        assertEquals(Geo.MAX_LAT, atan(sinh(PI)) * 180 / PI, 1e-12)
        assertTrue("${Geo.MAX_LAT}", Geo.MAX_LAT in 85.04..85.06)
        for (z in listOf(0, 4, 16)) {
            val n = Geo.tilesPerSide(z)
            val middle = Geo.project(0.0, 0.0, z)
            assertEquals(n / 2.0, middle.x, 1e-9); assertEquals(n / 2.0, middle.y, 1e-9)
            val seam = Geo.project(0.0, -180.0, z)
            assertEquals(0.0, seam.x, 1e-9); assertEquals(n / 2.0, seam.y, 1e-9)
            assertTrue("north end", abs(Geo.project(Geo.MAX_LAT, 0.0, z).y) < 1e-6)
            assertEquals(n.toDouble(), Geo.project(-Geo.MAX_LAT, 0.0, z).y, 1e-6)
        }
    }

    /** Longitude has no edge: 180 and -180 are the same meridian, and anything past it comes back. */
    @Test fun longitudeWrapsAtTheAntimeridian() {
        assertEquals(-180.0, Geo.wrapLon(180.0), 0.0); assertEquals(-179.0, Geo.wrapLon(181.0), 0.0)
        assertEquals(179.0, Geo.wrapLon(-181.0), 0.0); assertEquals(170.0, Geo.wrapLon(-190.0), 0.0)
        assertEquals(0.0, Geo.wrapLon(0.0), 0.0); assertEquals(0.0, Geo.wrapLon(-360.0), 0.0); assertEquals(0.0, Geo.wrapLon(720.0), 0.0)
        assertEquals(TileXY(15, 8), Geo.tileOf(0.0, 179.9999, 4)); assertEquals(TileXY(0, 8), Geo.tileOf(0.0, -179.9999, 4))
        assertEquals(Geo.tileOf(0.0, -180.0, 4), Geo.tileOf(0.0, 180.0, 4))
    }

    /** A view that crosses the antimeridian keeps its tiles in order, wrapping the column numbers. */
    @Test fun aViewAcrossTheAntimeridianWrapsItsTiles() {
        val crossing = Geo.tilesCovering(Bounds(20.0, -20.0, 170.0, -170.0), 2)
        assertEquals(listOf(TileXY(3, 1), TileXY(0, 1), TileXY(3, 2), TileXY(0, 2)), crossing)
        val world = Geo.tilesCovering(Bounds(Geo.MAX_LAT, -Geo.MAX_LAT, -180.0, 180.0), 2)
        assertEquals(16, world.size); assertEquals(16, world.distinct().size)
        assertTrue(world.containsAll(listOf(TileXY(0, 0), TileXY(3, 3))))
    }

    /** The whole world at any zoom: every tile once, none past the map. */
    @Test fun wholeWorldCoversEveryTile() {
        val world = Bounds(Geo.MAX_LAT, -Geo.MAX_LAT, -180.0, 180.0)
        assertEquals(listOf(TileXY(0, 0)), Geo.tilesCovering(world, 0))
        val tiles = Geo.tilesCovering(world, 3)
        assertEquals(64, tiles.size); assertEquals(64, tiles.distinct().size)
        tiles.forEach { assertTrue("($it)", it.x in 0..7 && it.y in 0..7) }
    }

    /** The grid of 5 by 5 points is 25 places in one call, north row first, longitudes wrapping over the seam. */
    @Test fun gridHasTheShapeTheDocNames() {
        val g = Geo.gridForView(Bounds(20.0, -20.0, 170.0, -170.0), 5, 5)
        assertEquals(25, g.size)
        assertEquals(LatLon(20.0, 170.0), g.first()); assertEquals(LatLon(-20.0, -170.0), g.last())
        assertEquals(listOf(LatLon(10.0, 170.0), LatLon(10.0, 175.0), LatLon(10.0, -180.0), LatLon(10.0, -175.0), LatLon(10.0, -170.0)), g.subList(5, 10))
        assertEquals(LatLon(0.0, 170.0), g[10]); assertEquals(LatLon(0.0, -170.0), g[14])
    }

    /** The grid never passes the 1000 points one request takes; a larger one is reduced, and a single point sits at the middle. */
    @Test fun gridStopsAtTheLimit() {
        val world = Bounds(Geo.MAX_LAT, -Geo.MAX_LAT, -180.0, 180.0)
        val big = Geo.gridForView(world, 100, 100)
        assertEquals(992, big.size)
        assertTrue(big.all { it.lat in -Geo.MAX_LAT..Geo.MAX_LAT && it.lon in -180.0..180.0 })
        assertEquals(1000, Geo.gridForView(world, 2000, 1).size)
        assertEquals(listOf(LatLon(0.0, 0.0)), Geo.gridForView(Bounds(20.0, -20.0, -10.0, 10.0), 1, 1))
    }

    /** The latitude limit is kept everywhere: projection, tiles and the grid. */
    @Test fun latitudeLimitIsKept() {
        assertEquals(Geo.MAX_LAT, Geo.clampLat(90.0), 0.0); assertEquals(-Geo.MAX_LAT, Geo.clampLat(-90.0), 0.0)
        assertEquals(0.0, Geo.clampLat(0.0), 0.0)
        assertEquals(TileXY(8, 0), Geo.tileOf(90.0, 0.0, 4)); assertEquals(TileXY(8, 15), Geo.tileOf(-90.0, 0.0, 4))
        assertEquals(Geo.MAX_LAT, Geo.gridForView(Bounds(90.0, 80.0, 0.0, 10.0), 3, 2).first().lat, 0.0)
    }

    /** A view counts the tiles it touches: one inside a tile, and one whose east edge lands on the seam. */
    @Test fun aViewCountsTheTilesItTouches() {
        assertEquals(listOf(TileXY(1, 1)), Geo.tilesCovering(Bounds(0.0, 0.0, 0.0, 90.0), 1))
        assertEquals(listOf(TileXY(1, 1), TileXY(0, 1)), Geo.tilesCovering(Bounds(0.0, 0.0, 0.0, 180.0), 1))
    }
}