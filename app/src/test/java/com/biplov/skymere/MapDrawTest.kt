package com.biplov.skymere

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import com.biplov.skymere.map.*
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.file.Files
import java.time.Duration

/** The map's first drawing: six tiles from a cache of the tests' own, the loading grid, and the credit line. */
@RunWith(RobolectricTestRunner::class) @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(sdk = [35], qualifiers = PHONE)
class MapDrawTest {
    @get:Rule val ui = createEmptyComposeRule()
    private var act: ActivityController<*>? = null
    /** A state read by the composition, so a test can make the map redraw itself. */
    private var tick by mutableStateOf(0)
    @After fun close() { act?.pause()?.stop()?.destroy(); act = null }

    private fun cache(server: Server = Server(), clock: () -> Long = { System.currentTimeMillis() }) = TileCache(Files.createTempDirectory("mapdraw").toFile(), server::get, clock)
    private fun map(cache: TileCache, view: Bounds = VIEW, zoom: Int = ZOOM, onCredit: () -> Unit = {}): ComponentActivity {
        val s = Robolectric.buildActivity(ComponentActivity::class.java).setup(); act = s; val a = s.get()
        a.setContent { tick; MapCanvas(view, zoom, cache, onCredit = onCredit) }; ui.waitForIdle(); return a
    }
    /** The picture of the screen, drawn the way [save] in [ScreenTest] draws it. */
    private fun shot(a: ComponentActivity): Bitmap {
        val v = a.window.decorView; val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888); v.draw(Canvas(b)); return b
    }
    /** True when all six tiles of [VIEW] are drawn in their own colour. */
    private fun drawn(a: ComponentActivity): Boolean = CENTERS.all { shot(a).getPixel(it.first, it.second) == RED }
    /** Waits for the loader's threads, which run for real, while the main looper is kept turning. */
    private fun until(what: String, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < end) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(25)); ui.waitForIdle(); if (cond()) return; Thread.sleep(10) }
        fail("waited for $what")
    }

    /** Six tiles from the cache are drawn in their place, and the credit of design 2.3 is on the map. */
    @Test fun sixTilesAreDrawnAndTheCreditShows() {
        val server = Server(); val a = map(cache(server))
        until("six tiles") { drawn(a) }
        assertEquals("six tiles, asked once each", 6, server.asked.size)
        ui.onNodeWithText(CREDIT).assertIsDisplayed()
    }

    /** Redrawing the map and loading the same view again ask for nothing: the cache serves what it holds. */
    @Test fun drawingAgainDoesNotAskForTilesAgain() {
        val server = Server(); val c = cache(server); val a = map(c)
        until("six tiles") { drawn(a) }; assertEquals(6, server.asked.size)
        repeat(3) { tick++; ui.waitForIdle() }
        assertEquals("redrawing asks for nothing", 6, server.asked.size); assertTrue("still drawn", drawn(a))
        val loaded = runBlocking { TileLoader(c).load(VIEW, ZOOM) }
        assertEquals(6, loaded.size); assertTrue("the second load came from the cache", loaded.all { it.image != null }); assertEquals(6, server.asked.size)
    }

    /** A body that is not a PNG stands in as the pale placeholder, and when the server goes down the stale tile is still drawn. */
    @Test fun aMissingTileStandsInAsAPlaceholderAndADownServerKeepsTheStaleTile() {
        var clock = START
        val server = Server(bad = setOf(TileSource.url(2, 3, 2)))
        val c = cache(server) { clock }; val a = map(c)
        until("five tiles and a placeholder") { val b = shot(a); CENTERS.take(5).all { b.getPixel(it.first, it.second) == RED } && b.getPixel(640, 384) == PLACEHOLDER }
        // The server goes down and the tiles go stale: the stale tiles are still drawn, the missing one stays missing, and nothing crashes.
        server.down = true; clock += 2 * 3_600_000L
        val loaded = runBlocking { TileLoader(c).load(VIEW, ZOOM) }
        assertEquals(6, loaded.size); assertNull("the tile that was never a picture", loaded[5].image); assertTrue("the stale tiles are shown", loaded.take(5).all { it.image != null })
    }

    /** The credit is described for the screen reader, as watchpoint 11 asks, and its tap goes to the page that hosts the map. */
    @Test fun theCreditIsDescribedAndItsTapGoesToThePage() {
        var taps = 0; map(cache(), onCredit = { taps++ })
        val credit = ui.onNodeWithText(CREDIT); credit.assertExists().assertHasClickAction()
        ui.onNodeWithContentDescription(CREDIT_HINT).assertExists()
        credit.performClick(); assertEquals(1, taps)
    }

    /** A whole-world view at zoom 16 must not allocate its tens of thousands of tiles: the view is capped to the cache's window (watchpoint 9). */
    @Test fun aWholeWorldViewCannotAskForTheWorld() {
        val loader = TileLoader(cache())
        val world = Bounds(Geo.MAX_LAT, -Geo.MAX_LAT, -180.0, 180.0)
        val tiles = loader.tilesFor(world, 16)
        assertEquals(TileCache.MEMORY, tiles.size); assertEquals("no tile twice", tiles.size, tiles.toSet().size)
        assertTrue(tiles.all { it.x in 0 until Geo.tilesPerSide(16) && it.y in 0 until Geo.tilesPerSide(16) })
        assertEquals("a zoom past the cap is clamped", TileCache.MEMORY, loader.tilesFor(world, 99).size)
        assertEquals("a view south of its north covers nothing", 0, loader.tilesFor(Bounds(10.0, 45.0, 0.0, 1.0), 4).size)
    }

    /** A view across the antimeridian draws both wrapped columns on the canvas, each column in its own place and not one of them off it (S3 fix 1). */
    @Test fun aViewAcrossTheAntimeridianDrawsBothWrappedColumns() {
        val server = Server(colorByColumn = true); val a = map(cache(server), view = CROSSING)
        // Column 3 (red) sits at the canvas left, the wrapped column 0 (blue) beside it, each row below the other.
        until("the wrapped columns in their places") {
            val b = shot(a)
            b.getPixel(128, 128) == RED && b.getPixel(128, 384) == RED && b.getPixel(384, 128) == BLUE && b.getPixel(384, 384) == BLUE
        }
        assertEquals("four tiles, asked once each", 4, server.asked.size)
    }

    /** A server that refuses every request with 403 stops being asked: at most the two concurrent downloads reach it, the rest of the view draws what the cache holds with no request behind it, and the latch holds across loads of one session (S3 fix 2, design 4.7). */
    @Test fun aRefusingServerIsAskedAtTwiceAtMostAndTheLatchHolds() {
        val server = Server(); server.refuse = true
        val loader = TileLoader(cache(server))
        val first = runBlocking { loader.load(VIEW, ZOOM) }
        assertTrue("the refusing server was asked at most twice, was ${server.asked.size}", server.asked.size in 1..2)
        assertTrue("no tile is drawn", first.all { it.image == null })
        val asked = server.asked.size
        assertTrue("the latch holds across loads: no further request", runBlocking { loader.load(VIEW, ZOOM) }.all { it.image == null } && server.asked.size == asked)
        val fresh = TileLoader(cache(server))
        assertTrue("a new session asks again and is refused again", runBlocking { fresh.load(VIEW, ZOOM) }.all { it.image == null } && server.asked.size > asked)
    }

    /** The tile server of the tests: it counts every request and answers with a picture, a body that is not one, or nothing at all. */
    private class Server(private val bad: Set<String> = emptySet(), private val colorByColumn: Boolean = false) {
        // The two downloads run at once, so the count is kept safe for both of them.
        val asked = java.util.Collections.synchronizedList(ArrayList<String>())
        var down = false
        var refuse = false
        fun get(request: String): String {
            val url = request.substringBefore('\n'); asked += url
            if (down) throw IOException("No route to host")
            if (refuse) return "403\nCache-Control: no-store\n\n"
            if (url in bad) return "200\nCache-Control: public, max-age=3600\n\nThis body is not a tile."
            // Column 3 in red and the wrapped column 0 in blue, so a test can tell the columns apart by their place.
            val color = if (!colorByColumn || url.split('/').getOrNull(4) == "3") RED else BLUE
            return "200\nCache-Control: public, max-age=3600\n\n" + png(color)
        }
    }

    private companion object {
        const val ZOOM = 2
        const val RED = 0xFFCC3344.toInt()
        const val BLUE = 0xFF3366CC.toInt()
        const val PLACEHOLDER = 0xFFDDDDDD.toInt()
        const val START = 1_700_000_000_000L
        /** The six tiles of [VIEW], north row first: (1,1) to (3,2) at zoom 2, each edge just inside its tile so no rounding pulls in a seventh. */
        val VIEW = Bounds(Geo.unproject(0.0, 1.001, ZOOM).lat, Geo.unproject(0.0, 2.999, ZOOM).lat, Geo.unproject(1.001, 0.0, ZOOM).lon, Geo.unproject(3.999, 0.0, ZOOM).lon)
        /** A view across the antimeridian, from 170 east to 170 west: two tile columns at zoom 2, the second wrapped (S3 fix 1). */
        val CROSSING = Bounds(20.0, -20.0, 170.0, -170.0)
        /** The middle of each tile's place on the phone screen: the tiles run (0,0) to (512,256) at 256 pixels a side. */
        val CENTERS = listOf(128 to 128, 384 to 128, 640 to 128, 128 to 384, 384 to 384, 640 to 384)

        /** A small solid PNG as the text [TileSource.fetch] carries bytes in, one character for each. */
        fun png(color: Int): String {
            val b = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888); b.eraseColor(color)
            val out = ByteArrayOutputStream(); b.compress(Bitmap.CompressFormat.PNG, 100, out)
            return String(out.toByteArray(), Charsets.ISO_8859_1)
        }
    }
}