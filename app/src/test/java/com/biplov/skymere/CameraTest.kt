package com.biplov.skymere

import com.biplov.skymere.map.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.pow

/** The camera's moves: a pan over the ground, a zoom that keeps its anchor still, and the limits that keep the view on the map (design 4.5). */
class CameraTest {
    private val mumbai = LatLon(19.0760, 72.8777)

    /** Where [place] sits on the screen of [camera] from the middle, in tile units at zoom [Z] grown to the camera's zoom: east and south positive. */
    private fun screenOffset(camera: Camera, place: LatLon): TilePoint {
        val a = Geo.project(place.lat, place.lon, Z); val c = Geo.project(camera.centerLat, camera.centerLon, Z)
        val grown = 2.0.pow(camera.zoom - Z)
        return TilePoint((a.x - c.x) * grown, (a.y - c.y) * grown)
    }

    /** 256 pixels move the middle one tile east through Geo, south the same way, and the other ways back; a pan does not zoom. Between zooms a pixel is worth less. */
    @Test fun aPanMovesTheMiddleByTheGroundUnderIt() {
        val start = Camera(0.0, 0.0, 12.0)
        val origin = Geo.project(0.0, 0.0, 12)
        val east = start.offsetBy(256.0, 0.0, 12.0)
        val oneTile = Geo.unproject(origin.x + 1.0, origin.y, 12)
        assertEquals("one tile-span east", oneTile.lon, east.centerLon, 1e-12); assertEquals(oneTile.lat, east.centerLat, 1e-12)
        assertEquals("a pan does not zoom", 12.0, east.zoom, 0.0)
        val south = start.offsetBy(0.0, 256.0, 12.0)
        assertEquals(Geo.unproject(origin.x, origin.y + 1.0, 12).lat, south.centerLat, 1e-12); assertTrue(south.centerLat < 0.0)
        assertEquals("half a tile west", oneTile.lon / -2, start.offsetBy(-128.0, 0.0, 12.0).centerLon, 1e-12)
        // At zoom 12.5 a tile is drawn at 256 times the square root of two pixels, so 256 pixels cover that much less ground.
        assertEquals(oneTile.lon / 2.0.pow(0.5), start.offsetBy(256.0, 0.0, 12.5).centerLon, 1e-12)
        assertEquals("the camera's own zoom is kept", 12.0, start.offsetBy(100.0, 100.0, 8.0).zoom, 0.0)
    }

    /** Two levels of zoom about Mumbai leave Mumbai where it is on the screen, before and after: the middle moves towards it. */
    @Test fun aZoomKeepsTheAnchorStill() {
        val before = Camera(18.0, 73.5, 10.0)
        val after = before.zoomBy(2.0, mumbai.lat, mumbai.lon)
        assertEquals(12.0, after.zoom, 0.0)
        val was = screenOffset(before, mumbai); val now = screenOffset(after, mumbai)
        assertTrue("the anchor is away from the middle", was.x < -1.0 && was.y < -1.0)
        assertEquals(was.x, now.x, 1e-9); assertEquals(was.y, now.y, 1e-9)
        val out = before.zoomBy(-1.0, mumbai.lat, mumbai.lon)
        assertEquals(9.0, out.zoom, 0.0); val gone = screenOffset(out, mumbai)
        assertEquals(was.x, gone.x, 1e-9); assertEquals(was.y, gone.y, 1e-9)
        // The anchor in the middle stays there, and no change is no change.
        val centre = Camera(0.0, 0.0, 12.0).zoomBy(1.0, 0.0, 0.0)
        assertEquals(0.0, centre.centerLon, 1e-12); assertEquals(0.0, centre.centerLat, 1e-12); assertEquals(13.0, centre.zoom, 0.0)
        assertEquals(before, before.zoomBy(0.0, mumbai.lat, mumbai.lon))
    }

    /** A zoom far past the limits is brought back by clamped, each way; zoomBy itself leaves the zoom as it comes. */
    @Test fun clampedKeepsTheZoomInsideTheLimits() {
        val start = Camera(0.0, 0.0, 12.0)
        assertEquals(16.0, start.zoomBy(64.0, 0.0, 0.0).clamped().zoom, 0.0)
        assertEquals(0.0, start.zoomBy(-64.0, 0.0, 0.0).clamped().zoom, 0.0)
        assertEquals(16.0, Camera(0.0, 0.0, 99.0).clamped().zoom, 0.0); assertEquals(0.0, Camera(0.0, 0.0, -5.0).clamped().zoom, 0.0)
        val far = start.zoomBy(64.0, 5.0, 5.0)
        assertEquals("clamped changes the zoom and nothing else", Camera(far.centerLat, far.centerLon, 16.0), far.clamped())
        assertEquals("zoomBy does not clamp", 76.0, start.zoomBy(64.0, 0.0, 0.0).zoom, 0.0)
    }

    /** clamped keeps the camera on the map: the latitude at the ends of the projection, the longitude wrapped at 180, and a camera already on the map as it is. */
    @Test fun clampedKeepsTheCameraOnTheMap() {
        val north = Camera(90.0, 180.0, 12.0).clamped()
        assertEquals(Geo.MAX_LAT, north.centerLat, 0.0); assertEquals(-180.0, north.centerLon, 0.0)
        val south = Camera(-90.0, 540.0, 12.0).clamped()
        assertEquals(-Geo.MAX_LAT, south.centerLat, 0.0); assertEquals(-180.0, south.centerLon, 0.0)
        assertEquals(-170.0, Camera(0.0, 190.0, 12.0).clamped().centerLon, 0.0)
        assertEquals(170.0, Camera(0.0, -190.0, 12.0).clamped().centerLon, 0.0)
        val home = Camera(mumbai.lat, mumbai.lon, 12.5)
        assertEquals(home, home.clamped())
    }

    /** A pan across the antimeridian comes out on the other side, east and west, and a pan over the pole stops where the projection ends. */
    @Test fun aPanAcrossTheAntimeridianWraps() {
        val east = Camera(0.0, 179.95, 12.0).offsetBy(512.0, 0.0, 12.0)
        assertTrue("two tiles east of 179.95 east is west of the seam", east.centerLon < 0.0)
        assertEquals(Geo.unproject(Geo.project(0.0, 179.95, 12).x + 2.0, Geo.project(0.0, 0.0, 12).y, 12).lon, east.centerLon, 1e-12)
        val west = Camera(0.0, -179.95, 12.0).offsetBy(-512.0, 0.0, 12.0)
        assertTrue(west.centerLon > 0.0)
        assertEquals(Geo.unproject(Geo.project(0.0, -179.95, 12).x - 2.0, Geo.project(0.0, 0.0, 12).y, 12).lon, west.centerLon, 1e-12)
        assertEquals(Geo.MAX_LAT, Camera(84.0, 0.0, 12.0).offsetBy(0.0, -100_000.0, 12.0).centerLat, 0.0)
        assertEquals(-Geo.MAX_LAT, Camera(-84.0, 0.0, 12.0).offsetBy(0.0, 100_000.0, 12.0).centerLat, 0.0)
    }

    /** An anchor across the antimeridian is taken the short way round: zooming there is zooming anywhere else, 100 degrees west. */
    @Test fun anAnchorAcrossTheAntimeridianIsTakenTheShortWay() {
        val seam = Camera(0.0, 179.9, 12.0).zoomBy(1.0, 0.0, -179.5)
        val plain = Camera(0.0, 79.9, 12.0).zoomBy(1.0, 0.0, 80.5)
        assertEquals(13.0, seam.zoom, 0.0)
        assertEquals(plain.centerLat, seam.centerLat, 1e-9)
        assertEquals(Geo.wrapLon(plain.centerLon + 100.0), seam.centerLon, 1e-9)
    }

    private companion object {
        /** The zoom the screen places are counted at; grown to the camera's own zoom, so any zoom compares. */
        const val Z = 10
    }
}
