package com.biplov.skymere

// S8 — the map screen wired to the app state (design 4.6 and section 5, row S8): the page opens over the scene on
// the scene's place and hour, the layer row and the radar chip are the page's own state, the radar index refreshes
// on the app's pacing rule without resetting the loop, the tile ask is capped, and back closes the page.

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.biplov.skymere.data.Grid
import com.biplov.skymere.data.GridHour
import com.biplov.skymere.data.GridPoint
import com.biplov.skymere.data.Pacing
import com.biplov.skymere.data.Place
import com.biplov.skymere.data.Radar
import com.biplov.skymere.data.RadarFrame
import com.biplov.skymere.data.RadarIndex
import com.biplov.skymere.map.Bounds
import com.biplov.skymere.map.Geo
import com.biplov.skymere.map.MapPage
import com.biplov.skymere.map.MapScreen
import com.biplov.skymere.map.RadarTiles
import com.biplov.skymere.map.TileCache
import com.biplov.skymere.map.keptRadarIndex
import com.biplov.skymere.map.updatedText
import com.biplov.skymere.map.viewAt
import com.biplov.skymere.ui.App
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/** The page on screen: it opens on the scene's place and hour, the radar chip turns the layer on and a weather
 *  chip turns it off again, and the tiles' failure is said in one line (design 4.6, 4.7, section 5). */
@RunWith(RobolectricTestRunner::class) @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(sdk = [35], qualifiers = PHONE)
class MapWiringTest {
    @get:Rule val ui = createEmptyComposeRule()
    private var act: org.robolectric.android.controller.ActivityController<*>? = null
    @org.junit.After fun close() { act?.pause()?.stop()?.destroy(); act = null }

    /** The radar fixture's own clock: the index generated at unix second 1798441800, fetched 327 seconds later. */
    private val NOW_F = 1_798_442_127_000L
    /** Mumbai, the place the page opens on. */
    private val PLACE = Place(1L, "Mumbai", "Maharashtra", "India", 19.07, 72.88)
    /** A grid three hours old with three hours to choose and places to draw, so the page has an hour bar, an
     *  "Updated 3 h ago", and nothing crashes on the cell side. */
    private val grid = Grid(
        List(25) { i -> GridPoint(19.0 + (i / 5) * 0.02, 72.8 + (i % 5) * 0.02, List(3) { NOW_F - 4 * 3_600_000L + it * 3_600_000L }.associateWith { GridHour(24.0 - i, 2.0, 8.0, 270.0, 60) }) },
        List(3) { NOW_F - 4 * 3_600_000L + it * 3_600_000L }, NOW_F - 3 * 3_600_000L,
    )

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) {
        act?.pause()?.stop()?.destroy() // one window at a time, so a test that shows twice does not see the first page
        val s = Robolectric.buildActivity(ComponentActivity::class.java).setup(); act = s
        s.get().setContent { CompositionLocalProvider(LocalInspectionMode provides true) { content() } }
        ui.waitForIdle(); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(25)); ui.waitForIdle()
    }

    /** Waits for [cond] while the tile fetch and the index fetch have their way with the threads, then asserts it. */
    private fun until(cond: () -> Boolean) {
        repeat(100) { if (cond()) return; shadowOf(Looper.getMainLooper()).idle(); ui.waitForIdle(); Thread.sleep(20) }
        assertTrue("the page never came to it", cond())
    }

    private fun tileCache() = TileCache(Files.createTempDirectory("mapwiring").toFile(), { throw IOException("no network in tests") })
    private fun radarTiles() = RadarTiles(Files.createTempDirectory("mapwiringradar").toFile(), { null })

    /** The page opens on the scene's place and hour: the hour bar, the layer row with the radar chip behind it, and
     *  both credits the licences ask for (design 4.6, 4.8, section 5). */
    @Test fun thePageOpensOnTheScenesPlaceAndHour() {
        show { MapPage(PLACE, 0, {}, grid = grid, cache = tileCache(), radarTiles = radarTiles(), fetchIndex = { null }, now = { NOW_F }) }
        ui.onNodeWithContentDescription("Hour of the day, hour 1 of 3. Drag or tap to choose the hour.").assertIsDisplayed()
        ui.onNodeWithContentDescription("Temperature layer, tap to show").assertIsDisplayed()
        ui.onNodeWithContentDescription("Radar layer, tap to show").assertIsDisplayed()
        ui.onNodeWithContentDescription("© OpenStreetMap contributors, tap to open the OpenStreetMap copyright page").assertExists()
        ui.onNodeWithContentDescription("Weather data by Open-Meteo.com, tap to open open-meteo.com").assertExists()
        ui.onNodeWithText("Updated 3 h ago").assertExists()
    }

    /** The radar chip turns the layer on — the scrubber and the RainViewer credit arrive with the index — and a
     *  weather chip turns it off again, one layer at a time besides None (design 4.9, section 5). */
    @Test fun theRadarChipTurnsTheLayerOnAndAWeatherChipTurnsItOff() {
        // The fixture read the way RadarTest reads it: a resource lookup off the interface thread, or from a
        // class outside the ScreenTest family, finds nothing under Robolectric.
        val indexJson = javaClass.getResource("/api/radar-maps.json")!!.readText()
        show { MapPage(PLACE, 0, {}, grid = grid, cache = tileCache(), radarTiles = radarTiles(), fetchIndex = { indexJson }, now = { NOW_F }) }
        ui.onNodeWithContentDescription("Radar layer, tap to show").performClick()
        ui.onNodeWithContentDescription("Radar layer, shown").assertExists()
        until { ui.onAllNodesWithContentDescription("Radar frame, frame 13 of 13. Drag or tap to choose the frame.").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Weather data by RainViewer").assertExists()
        ui.onNodeWithContentDescription("Temperature layer, tap to show").performClick()
        ui.onNodeWithContentDescription("Radar layer, tap to show").assertExists()
        ui.onAllNodesWithContentDescription("Radar frame, frame 13 of 13. Drag or tap to choose the frame.").assertCountEquals(0)
    }

    /** When every tile ask fails, the map says so in one line and keeps the credit and the controls (design 4.7). */
    @Test fun theMapSaysWhenTheTilesDidNotLoad() {
        show { MapScreen(Bounds(19.10, 19.00, 72.80, 72.85), 12, tileCache(), null, null, 0, null, {}, {}, {}) }
        ui.onNodeWithText("Map tiles did not load").assertIsDisplayed()
        ui.onNodeWithContentDescription("© OpenStreetMap contributors, tap to open the OpenStreetMap copyright page").assertExists()
        ui.onNodeWithContentDescription("Weather data by Open-Meteo.com, tap to open open-meteo.com").assertExists()
        ui.onAllNodesWithContentDescription("Hour of the day, hour 1 of 3. Drag or tap to choose the hour.").assertCountEquals(0)
    }

    /** The app composes the page over the covered scene, and back closes it again (design section 5, row S8's test). */
    @Test fun theMapOpensFromTheStateAndBackClosesIt() {
        val m = model(1)
        var open by mutableStateOf(true)
        val s = Robolectric.buildActivity(ComponentActivity::class.java).setup(); act = s
        s.get().setContent { CompositionLocalProvider(LocalInspectionMode provides true) { App(m, mapOpen = open, onMapOpen = { open = it }, mapCache = tileCache(), mapFetchIndex = { null }) } }
        ui.waitForIdle(); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(25)); ui.waitForIdle()
        ui.onNodeWithContentDescription("Temperature layer, tap to show").assertIsDisplayed()
        ui.onNodeWithContentDescription("Radar layer, tap to show").assertExists()
        s.get().onBackPressedDispatcher.onBackPressed()
        assertFalse(open)
        ui.waitForIdle(); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(25)); ui.waitForIdle()
        ui.onAllNodesWithContentDescription("Temperature layer, tap to show").assertCountEquals(0)
        ui.onAllNodesWithContentDescription("Radar layer, tap to show").assertCountEquals(0)
    }
}

/** The pieces of the wiring that are plain functions: the opening view, the index refresh that keeps the loop,
 *  the capped tile ask, and the age of an old grid (design 4.6, 4.9, section 5; S7 review notes 1 and 2). */
class MapWiringUnitTest {
    /** The view opens on the place, a few degrees across at the city zoom, and across the antimeridian it comes
     *  out with its west east of its east, which the tile counter takes in its stride (design 4.6). */
    @Test fun theOpeningViewCentersThePlace() {
        val p = Place(1L, "Mumbai", "Maharashtra", "India", 19.07, 72.88)
        val v = viewAt(p, 12, 1080f, 1920f)
        assertTrue("the place sits inside the view", v.north > 19.07 && v.south < 19.07 && v.west < 72.88 && v.east > 72.88)
        assertEquals("the place sits at the middle in longitude", 72.88, (v.west + v.east) / 2, 1e-6)
        assertTrue("a phone screen at the city zoom shows a few degrees, not the world", v.north - v.south < 2.0)
        val far = viewAt(p.copy(lon = 179.9), 12, 1080f, 1920f)
        assertTrue("across the antimeridian the west comes out east of the east", far.west > far.east)
        val centre = Geo.unproject(Geo.project(19.07, 72.88, 12).x, Geo.project(19.07, 72.88, 12).y, 12)
        assertEquals(72.88, centre.lon, 1e-6); assertEquals(19.07, centre.lat, 1e-4)
    }

    /** A refresh whose frames did not change keeps the old index — the same instance — so the playback loop and
     *  the scrubber never reset under the user's hand (S7 review note 1). */
    @Test fun aRefreshKeepsTheLoopWhenTheFramesDidNotChange() {
        val a = RadarIndex("https://tilecache.rainviewer.com", 100, listOf(RadarFrame(1, "/a")), emptyList(), 0)
        val b = RadarIndex("https://tilecache.rainviewer.com", 100, listOf(RadarFrame(1, "/a")), emptyList(), 5) // same frames, fetched later
        val c = RadarIndex("https://tilecache.rainviewer.com", 101, listOf(RadarFrame(1, "/a"), RadarFrame(2, "/b")), emptyList(), 0) // a new frame
        assertSame("the first index stands as it is", a, keptRadarIndex(null, a))
        assertSame(a, keptRadarIndex(a, null))
        assertSame("the same frames keep the same index", a, keptRadarIndex(a, b))
        assertSame("a changed frame swaps the index", c, keptRadarIndex(a, c))
    }

    /** The index is asked for at once and then on the radar's own ten-minute rule, backing off after a failure as
     *  the rest of the app does (design 4.9, data/Store.kt Pacing). */
    @Test fun theRadarIndexRefreshesOnThePacingRule() {
        val pacing = Pacing()
        val gen = 1_798_441_800_000L // the fixture index's generated time, in milliseconds
        assertTrue("the first ask goes out at once", pacing.due(null, gen))
        assertFalse("five minutes old is still fresh", pacing.due(gen, gen + 5 * 60_000L, Radar.FRESH))
        assertTrue("ten minutes old is stale, ask again", pacing.due(gen, gen + 10 * 60_000L, Radar.FRESH))
        pacing.failed(gen + 10 * 60_000L)
        assertFalse("a failure backs the ask off", pacing.due(gen, gen + 10 * 60_000L + 30_000L, Radar.FRESH))
        assertTrue("and the back-off passes", pacing.due(gen, gen + 10 * 60_000L + 60_000L, Radar.FRESH))
    }

    /** The tile ask is capped: a city view asks for its one tile and nothing dropped, a world view keeps the first
     *  sixteen and counts the rest instead of asking a thousand (S7 review note 2, design 4.9's budget). */
    @Test fun theTileLoadIsCappedAndTheDropCounted() {
        val city = Bounds(19.35, 18.80, 72.57, 73.17)
        val small = Radar.tilesForLoad(city, 6)
        assertNotNull(small)
        assertEquals("a city view asks for every tile it needs", Radar.tilesFor(city, 6)!!.size, small!!.tiles.size)
        assertEquals(0, small.dropped)
        val world = Bounds(85.0, -85.0, -180.0, 180.0)
        val all = Radar.tilesFor(world, 5)!!
        val wide = Radar.tilesForLoad(world, 5)
        assertNotNull(wide)
        assertEquals(Radar.MAX_LOAD, wide!!.tiles.size)
        assertEquals((all.size - Radar.MAX_LOAD).coerceAtLeast(0), wide.dropped)
        assertTrue("a world view really would ask more than the cap", all.size > Radar.MAX_LOAD)
        assertNull("with the flag off there is no ask at all", Radar.tilesForLoad(world, 5, on = false))
    }

    /** An old grid is told at the bottom and a fresh one says nothing (design section 5). */
    @Test fun anOldGridIsToldAndAFreshOneIsNot() {
        val now = 1_798_442_127_000L
        assertNull(updatedText(now - 10 * 60_000L, now))
        assertEquals("Updated 30 min ago", updatedText(now - 30 * 60_000L, now))
        assertEquals("Updated 45 min ago", updatedText(now - 45 * 60_000L, now))
        assertEquals("Updated 3 h ago", updatedText(now - 3 * 3_600_000L, now))
    }
}