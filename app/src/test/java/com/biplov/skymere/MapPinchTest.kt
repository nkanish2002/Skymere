package com.biplov.skymere

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import com.biplov.skymere.map.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.nio.file.Files

/**
 * The pinch of S4 through the real wiring (design 4.5): while the fingers move apart and along, the ground under the
 * middle of the fingers stays under it, which is what keeps a pinch from slipping (the note of the S4 review).
 */
@RunWith(RobolectricTestRunner::class) @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(sdk = [35], qualifiers = PHONE)
class MapPinchTest {
    @get:Rule val ui = createEmptyComposeRule()
    private var act: ActivityController<*>? = null
    @After fun close() { act?.pause()?.stop()?.destroy(); act = null }

    /** The place on the ground under the canvas point [x], [y] of [camera] on a canvas [w] by [h] pixels, as MapCanvas works it out. */
    private fun ground(camera: Camera, x: Float, y: Float, w: Double, h: Double): LatLon { val moved = camera.offsetBy(x.toDouble() - w / 2, y.toDouble() - h / 2, camera.zoom); return LatLon(moved.centerLat, moved.centerLon) }
    /** The ground under the canvas point, in tile units of zoom 12, so that its parts come out in pixels at 256 a tile. */
    private fun under(camera: Camera, point: Offset, w: Double, h: Double): TilePoint = ground(camera, point.x, point.y, w, h).let { Geo.project(it.lat, it.lon, 12) }

    @Test fun theGroundUnderTheFingersStaysStillThroughAPinchThatMoves() {
        val moves = ArrayList<Camera>()
        val s = Robolectric.buildActivity(ComponentActivity::class.java).setup(); act = s
        // A tile server that refuses every request, so the loader stops at once and only the gesture is at work.
        val cache = TileCache(Files.createTempDirectory("mappinch").toFile(), { "403\n\n" }, { 0L })
        val view = Bounds(20.0, 18.0, 72.0, 74.0)
        s.get().setContent { MapCanvas(view, 12, cache, onCredit = {}, onCamera = { moves += it }) }
        ui.waitForIdle()
        val root = ui.onRoot().fetchSemanticsNode().size; val w = root.width.toDouble(); val h = root.height.toDouble()
        val left = Offset((w / 2 - 50).toFloat(), (h / 2).toFloat()); val right = Offset((w / 2 + 50).toFloat(), (h / 2).toFloat())
        val steps = 10
        /** The fingers after step [k]: 100 pixels apart at first and 400 at the end, their middle 200 pixels east of where it began. */
        val fingers = { k: Int -> listOf(Offset(left.x + 200f * k / steps, left.y), Offset(left.x + 100 + 300f * k / steps + 200f * k / steps, left.y)) }
        ui.onRoot().performTouchInput {
            down(0, left); down(1, right)
            for (k in 1..steps) { updatePointerTo(0, fingers(k)[0]); updatePointerTo(1, fingers(k)[1]); move(16L) }
            up(0); up(1)
        }
        ui.waitForIdle()
        val n = moves.size
        assertTrue("the steps after the touch slop, were $n", n in 2..steps)
        val middle = { k: Int -> Offset((fingers(k)[0].x + fingers(k)[1].x) / 2, left.y) }
        for (i in 1 until n) {
            // Step k moved the fingers from middle(k) to middle(k + 1), and the camera from moves[i - 1] to moves[i]: the ground under the one is under the other.
            val k = steps - n + i
            val before = under(moves[i - 1], middle(k), w, h); val after = under(moves[i], middle(k + 1), w, h)
            assertEquals("step $i: the ground under the middle of the fingers, east in pixels", before.x * 256, after.x * 256, 1e-6)
            assertEquals("step $i: south in pixels", before.y * 256, after.y * 256, 1e-6)
        }
        assertTrue("the pinch zoomed in", moves.last().zoom > 12.0)
    }
}
