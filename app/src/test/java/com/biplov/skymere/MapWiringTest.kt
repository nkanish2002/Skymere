package com.biplov.skymere

// S8 — the map screen wired to the app state (design 4.6 and section 5, row S8): the page opens over the scene on
// the scene's place, day and hour, the layer row and the radar chip are the page's own state, the grid of the view
// is asked for once and arrives at the page (S8 fix 1), the scene's chosen day indexes it (S8 fix 2), a failed call
// is said and draws nothing, the radar index refreshes on the app's pacing rule without resetting the loop and is
// kept for the next opening, the tile ask is capped, and back closes the page.

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.biplov.skymere.data.Grid
import com.biplov.skymere.data.GridHour
import com.biplov.skymere.data.GridParser
import com.biplov.skymere.data.GridPoint
import com.biplov.skymere.data.Pacing
import com.biplov.skymere.data.Place
import com.biplov.skymere.data.Radar
import com.biplov.skymere.data.RadarFrame
import com.biplov.skymere.data.RadarIndex
import com.biplov.skymere.data.ServiceException
import com.biplov.skymere.data.Trouble
import com.biplov.skymere.map.Bounds
import com.biplov.skymere.map.ChosenDay
import com.biplov.skymere.map.Geo
import com.biplov.skymere.map.hoursOf
import com.biplov.skymere.map.MapPage
import com.biplov.skymere.map.MapScreen
import com.biplov.skymere.map.RadarTiles
import com.biplov.skymere.map.TileCache
import com.biplov.skymere.map.keptRadarIndex
import com.biplov.skymere.map.radarPacedOn
import com.biplov.skymere.map.updatedText
import com.biplov.skymere.map.viewAt
import com.biplov.skymere.ui.App
import java.io.IOException
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The page on screen: it opens on the scene's place and hour, the radar chip turns the layer on and a weather
 *  chip turns it off again, and the tiles' failure is said in one line (design 4.6, 4.7, section 5). */
@RunWith(RobolectricTestRunner::class) @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(sdk = [35], qualifiers = PHONE)
class MapWiringTest {
    @get:Rule val ui = createEmptyComposeRule()
    private var act: org.robolectric.android.controller.ActivityController<ComponentActivity>? = null
    @org.junit.After fun close() { act?.pause()?.stop()?.destroy(); act = null }

    /** The radar fixture's own clock: the index generated at unix second 1798441800, fetched 327 seconds later. */
    private val NOW_F = 1_798_442_127_000L
    /** Mumbai, the place the page opens on. */
    private val PLACE = Place(1L, "Mumbai", "Maharashtra", "India", 19.07, 72.88)
    /** A grid three hours old with three hours to choose and places to draw, so the page has an hour bar, an
     *  "Updated 3 h ago", and nothing crashes on the cell side. */
    private val grid = Grid(
        List(25) { i -> GridPoint(19.0 + (i / 5) * 0.02, 72.8 + (i % 5) * 0.02, List(3) { NOW_F / 1000 - 4 * 3_600L + it * 3_600L }.associateWith { GridHour(24.0 - i, 2.0, 8.0, 270.0, 60) }) },
        List(3) { NOW_F / 1000 - 4 * 3_600L + it * 3_600L }, NOW_F - 3 * 3_600_000L,
    )
    /** The day of those hours, read on the clock of the coordinate zero, where all three fall on 28 December 2026. */
    private val DAY = ChosenDay(Instant.ofEpochMilli(NOW_F).atZone(ZoneOffset.UTC).toLocalDate(), ZoneOffset.UTC)
    private val BAR = "Hour of the day, 28 December, hour 1 of 3. Drag or tap to choose the hour."
    private val SCRUBBER = "Radar frame, frame 13 of 13. Drag or tap to choose the frame."

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) {
        act?.pause()?.stop()?.destroy() // one window at a time, so a test that shows twice does not see the first page
        val s = Robolectric.buildActivity(ComponentActivity::class.java).setup(); act = s
        s.get().setContent { CompositionLocalProvider(LocalInspectionMode provides true) { content() } }
        settle()
    }

    /** The whole app with the map open over the scene, as production opens it from the state: nothing of the grid is injected into the page — the model asks for it itself — and only the tile cache and the radar index answer keep the network shut. */
    private fun app(m: WeatherModel, open: MutableState<Boolean>) {
        show { App(m, mapOpen = open.value, onMapOpen = { open.value = it }, mapCache = tileCache(), mapFetchIndex = { null }) }
    }

    private fun settle() { ui.waitForIdle(); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)); ui.waitForIdle() }

    /** Waits for [cond] while the tile fetch and the index fetch have their way with the threads, then asserts it. */
    private fun until(cond: () -> Boolean) {
        repeat(150) { if (cond()) return; shadowOf(Looper.getMainLooper()).idle(); ui.waitForIdle(); Thread.sleep(20) }
        assertTrue("the page never came to it", cond())
    }

    private fun there(what: String) = { ui.onAllNodes(hasContentDescription(what, substring = true)).fetchSemanticsNodes().isNotEmpty() }
    private fun hasClickLabel(t: String) = SemanticsMatcher("click label $t") { it.config.getOrNull(SemanticsActions.OnClick)?.label == t }
    private fun tileCache() = TileCache(Files.createTempDirectory("mapwiring").toFile(), { throw IOException("no network in tests") })
    private fun radarTiles() = RadarTiles(Files.createTempDirectory("mapwiringradar").toFile(), { null })

    /** The page opens on the scene's place and hour: the hour bar, the layer row with the radar chip behind it, and
     *  both credits the licences ask for (design 4.6, 4.8, section 5). */
    @Test fun thePageOpensOnTheScenesPlaceAndHour() {
        show { MapPage(PLACE, 0, {}, grid = grid, day = DAY, cache = tileCache(), radarTiles = radarTiles(), fetchIndex = { null }, now = { NOW_F }) }
        ui.onNodeWithContentDescription(BAR).assertIsDisplayed()
        ui.onNodeWithContentDescription("Temperature layer, tap to show").assertIsDisplayed()
        ui.onNodeWithContentDescription("Radar layer, tap to show").assertIsDisplayed()
        ui.onNodeWithContentDescription("© OpenStreetMap contributors, tap to open the OpenStreetMap copyright page").assertExists()
        ui.onNodeWithContentDescription("Weather data by Open-Meteo.com, tap to open open-meteo.com").assertExists()
        ui.onNodeWithText("Updated 3 h ago").assertExists()
    }

    /** The radar chip turns the layer on — the scrubber and the RainViewer credit arrive with the index — and a
     *  weather chip turns it off again, one layer at a time besides None (design 4.9, section 5). While the radar
     *  is up the None chip is not on offer: the radar's own chip puts it down (S8 review note 5). */
    @Test fun theRadarChipTurnsTheLayerOnAndAWeatherChipTurnsItOff() {
        // The fixture read the way RadarTest reads it: a resource lookup off the interface thread, or from a
        // class outside the ScreenTest family, finds nothing under Robolectric.
        val indexJson = javaClass.getResource("/api/radar-maps.json")!!.readText()
        show { MapPage(PLACE, 0, {}, grid = grid, day = DAY, cache = tileCache(), radarTiles = radarTiles(), fetchIndex = { indexJson }, now = { NOW_F }) }
        ui.onNodeWithContentDescription("Radar layer, tap to show").performClick()
        ui.onNodeWithContentDescription("Radar layer, shown").assertExists()
        until { ui.onAllNodesWithContentDescription(SCRUBBER).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Weather data by RainViewer").assertExists()
        ui.onAllNodesWithContentDescription("No layer, tap to show").assertCountEquals(0)
        ui.onNodeWithContentDescription("Temperature layer, tap to show").performClick()
        ui.onNodeWithContentDescription("Radar layer, tap to show").assertExists()
        ui.onNodeWithContentDescription("No layer, tap to show").assertExists()
        ui.onAllNodesWithContentDescription(SCRUBBER).assertCountEquals(0)
    }

    /** When every tile ask fails, the map says so in one line and keeps the credit and the controls (design 4.7). */
    @Test fun theMapSaysWhenTheTilesDidNotLoad() {
        show { MapScreen(Bounds(19.10, 19.00, 72.80, 72.85), 12, tileCache(), null, null, null, 0, null, {}, {}, {}) }
        ui.onNodeWithText("Map tiles did not load").assertIsDisplayed()
        ui.onNodeWithContentDescription("© OpenStreetMap contributors, tap to open the OpenStreetMap copyright page").assertExists()
        ui.onNodeWithContentDescription("Weather data by Open-Meteo.com, tap to open open-meteo.com").assertExists()
        ui.onAllNodesWithContentDescription(BAR).assertCountEquals(0)
    }

    /** The app composes the page over the covered scene, and back closes it again (design section 5, row S8's test). */
    @Test fun theMapOpensFromTheStateAndBackClosesIt() {
        val m = model(1)
        val open = mutableStateOf(true)
        app(m, open); val s = act!!
        ui.onNodeWithContentDescription("Temperature layer, tap to show").assertIsDisplayed()
        ui.onNodeWithContentDescription("Radar layer, tap to show").assertExists()
        s.get().onBackPressedDispatcher.onBackPressed()
        assertFalse(open.value)
        settle()
        ui.onAllNodesWithContentDescription("Temperature layer, tap to show").assertCountEquals(0)
        ui.onAllNodesWithContentDescription("Radar layer, tap to show").assertCountEquals(0)
    }

    /** The page keeps clear of the system bars. The owner's run of the 1.3.0 build had the layer row drawn under the
     *  status bar and the hour bar under the navigation bar. With a status bar 100 pixels tall and a navigation bar
     *  50 handed to the window, the chips start below the one and the hour bar ends above the other. */
    @Test fun thePageKeepsClearOfTheSystemBars() {
        val m = model(1); val open = mutableStateOf(true); app(m, open); val a = act!!.get(); val decor = a.window.decorView
        ui.onNodeWithContentDescription("Temperature layer, tap to show").assertIsDisplayed()
        val bars = WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 100, 0, 0)).setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, 50)).build()
        ViewCompat.dispatchApplyWindowInsets(decor, bars); settle()
        val chips = ui.onNodeWithContentDescription("Temperature layer, tap to show").fetchSemanticsNode().boundsInRoot
        assertTrue("the chips start at ${chips.top}", chips.top >= 100)
        until(there("Hour of the day, 24 December, hour")); val bar = ui.onAllNodesWithContentDescription("Hour of the day, 24 December, hour", substring = true).fetchSemanticsNodes().first().boundsInRoot
        assertTrue("the hour bar ends at ${bar.bottom} of ${decor.height}", bar.bottom <= decor.height - 50)
        ui.onNodeWithContentDescription("© OpenStreetMap contributors, tap to open the OpenStreetMap copyright page").assertIsDisplayed()
    }

    /** S8 fix 1 (design 4.3, 4.6): the map opened from the state asks the model for the weather of its view and
     *  for the air of it exactly once — through the page's own report of its view, with nothing of the grid
     *  injected, as in production — the taps on the layer row ask for nothing more, and the answer arrives at the
     *  page as the chosen day's hours on the bar and as the model's grids. */
    @Test fun theMapAsksForItsGridOnceAndTheAnswerArrivesAtThePage() {
        var grids = 0; var airs = 0; lateinit var asked: String
        val m = model(1, serve = { u -> when { isGridAir(u) -> airs++; isGrid(u) -> { grids++; asked = u }; else -> Unit }; null })
        val open = mutableStateOf(true)
        app(m, open)
        until(there("Hour of the day, 24 December, hour"))
        assertEquals("one grid for the view", 1, grids); assertEquals("one air grid for it", 1, airs)
        assertEquals("the view's 25 places asked for in one call", 25, asked.substringAfter("latitude=").substringBefore('&').split(',').size)
        assertEquals("seven days, as the design's call", true, "forecast_days=7" in asked)
        ui.onNodeWithContentDescription("Temperature layer, tap to show").performClick()
        ui.onNodeWithContentDescription("Temperature layer, shown").assertIsDisplayed()
        ui.onNodeWithContentDescription("Rain layer, tap to show").performClick()
        ui.onNodeWithContentDescription("No layer, tap to show").performClick()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300)); settle()
        assertEquals("the taps ask for nothing more", 1, grids); assertEquals(1, airs)
        assertNotNull("the grid is the model's", m.grid(m.current!!)); assertNotNull(m.airGrid(m.current!!)); assertNull(m.gridTrouble(m.current!!))
        ui.onAllNodesWithText("Can't reach the weather service").assertCountEquals(0)
    }

    /** S8 fix 2 (design 4.6, "the same place, day and hour"): the page shows the scene's chosen day — the bar
     *  names it for the screen reader and offers its 24 hours — and a day chosen in the scene before the map is
     *  opened again re-indexes the page to that day's hours with no second request. */
    @Test fun theScenesChosenDayIndexesTheGrid() {
        var grids = 0
        val m = model(1, serve = { u -> if (isGrid(u) && "air-quality" !in u) grids++; null })
        val open = mutableStateOf(true)
        app(m, open); val a = act!!
        until(there("Hour of the day, 24 December, hour")); until(there("of 24. Drag or tap to choose the hour."))
        assertEquals(1, grids)
        a.get().onBackPressedDispatcher.onBackPressed(); settle(); assertFalse(open.value)
        // The week below the scene, opened as a finger opens it, and Saturday chosen in it; then the week is closed.
        ui.onRoot().performTouchInput { click(Offset(centerX, bottom - with(ui.density) { 12.dp.toPx() })) }; settle(); settle()
        ui.onNode(hasContentDescription("Saturday", substring = true) and hasClickLabel("Show this day")).performClick(); settle()
        a.get().onBackPressedDispatcher.onBackPressed(); settle()
        ui.onAllNodes(hasClickLabel("Show this day")).assertCountEquals(0)
        open.value = true; settle()
        until(there("Hour of the day, 26 December, hour")); until(there("of 24. Drag or tap to choose the hour."))
        ui.onAllNodes(hasContentDescription("24 December", substring = true)).assertCountEquals(0)
        assertEquals("another day is the same answer re-indexed, not another request", 1, grids)
    }

    /** S8 fix 1 (design 4.3, 4.7): a grid call that fails with nothing on hand is said in one line over the tiles,
     *  and the page draws no value and offers no hour: never a zero in the weather's place. */
    @Test fun aFailedGridCallIsSaidAndNothingIsDrawn() {
        val m = model(1, serve = { u -> if (isGrid(u)) throw ServiceException(Trouble.UNREACHABLE) else null })
        app(m, mutableStateOf(true))
        until { ui.onAllNodesWithText("Can't reach the weather service").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Can't reach the weather service").assertIsDisplayed()
        ui.onNodeWithContentDescription("Temperature layer, tap to show").performClick(); settle()
        ui.onNodeWithContentDescription("Temperature layer, shown").assertIsDisplayed()
        ui.onAllNodes(hasContentDescription("Hour of the day", substring = true)).assertCountEquals(0)
        ui.onAllNodesWithText("Updated", substring = true).assertCountEquals(0)
        assertNull(m.grid(m.current!!)); assertEquals(Trouble.UNREACHABLE, m.gridTrouble(m.current!!))
        ui.onNodeWithContentDescription("© OpenStreetMap contributors, tap to open the OpenStreetMap copyright page").assertExists()
    }

    /** Design 4.9, as the S8 review asked: the index the app keeps opens the radar layer at once — before any
     *  answer, offline too — and a fresh answer is handed to the app with the time it was fetched. */
    @Test fun theKeptRadarIndexOpensTheLayerAtOnceAndAFreshOneIsKept() {
        val json = javaClass.getResource("/api/radar-maps.json")!!.readText()
        var asked = 0; var kept: Pair<String, Long>? = null
        @androidx.compose.runtime.Composable fun page(fetch: () -> String?, keptIndex: () -> RadarIndex?, at: () -> Long) = MapPage(PLACE, 0, {}, grid = grid, day = DAY, cache = tileCache(), radarTiles = radarTiles(), fetchIndex = { asked++; fetch() }, keptIndex = keptIndex, keepIndex = { t, time -> kept = t to time }, now = at)
        fun open() { ui.onNodeWithContentDescription("Radar layer, tap to show").performClick(); until { ui.onAllNodesWithContentDescription(SCRUBBER).fetchSemanticsNodes().isNotEmpty() }; settle() }
        show { page({ null }, { Radar.parse(json, NOW_F - 327_000L) }, { NOW_F }) } // offline, with the kept index fresh on its generated time
        open()
        ui.onNodeWithText("Weather data by RainViewer").assertExists()
        assertEquals("the kept index opens the layer, and fresh as it is nothing is asked", 0, asked)
        show { page({ null }, { Radar.parse(json, NOW_F - 327_000L) }, { NOW_F + 11 * 60_000L }) } // offline, the kept index eleven minutes old
        open()
        until { asked == 1 }; settle()
        assertEquals("old enough to be asked for again, once; the failure is not retried at once", 1, asked)
        assertEquals("nothing is kept of a failed ask", null, kept)
        show { page({ json }, { Radar.parse(json, NOW_F - 327_000L) }, { NOW_F + 11 * 60_000L }) } // online, eleven minutes after the index on disk
        open()
        until { kept != null }
        assertEquals("the fresh answer is kept with its fetch time", json to NOW_F + 11 * 60_000L, kept)
    }
}

/** The pieces of the wiring that are plain functions: the opening view, the chosen day's hours of a grid, the
 *  index refresh that keeps the loop and paces on what it has, the capped tile ask, and the age of an old grid
 *  (design 4.2, 4.3, 4.6, 4.9, section 5; S7 review notes 1 and 2, S8 review notes 3 and 4). */
class MapWiringUnitTest {
    /** The view opens on the place, a few degrees across at the city zoom, and across the antimeridian it comes
     *  out with its west east of its east, which the tile counter takes in its stride (design 4.6). The camera's
     *  view about any centre is laid out the same way. */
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
        assertEquals("the view about a centre is the view about a place there", v, viewAt(com.biplov.skymere.map.LatLon(19.07, 72.88), 12, 1080f, 1920f))
        val moved = viewAt(com.biplov.skymere.map.LatLon(19.07, 73.0), 12, 1080f, 1920f)
        assertEquals(73.0, (moved.west + moved.east) / 2, 1e-6); assertEquals("as wide as before", v.lonSpan, moved.lonSpan, 1e-9)
    }

    /** The chosen day picks its hours out of the seven-day answer by the place's clock (design 4.2, 4.6): the real
     *  saved answer of Mumbai gives 24 hours to each of its seven days and none to a day it does not hold; the
     *  clock hour of the scene finds its hour, the next one where the clock skipped it, and the last for the
     *  midnight that ends the day. */
    @Test fun theChosenDayPicksItsHoursOutOfTheGrid() {
        val g = GridParser.parse(javaClass.getResource("/api/grid-mumbai.json")!!.readText(), 0)
        assertEquals(168, g.times.size)
        val mumbai = ZoneId.of("Asia/Kolkata")
        val first = Instant.ofEpochSecond(g.times.first()).atZone(mumbai).toLocalDate()
        for (n in 0..6) {
            val hours = g.hoursOf(ChosenDay(first.plusDays(n.toLong()), mumbai))
            assertEquals("day $n", 24, hours.times.size)
            assertEquals("its hours, in order", g.times.drop(n * 24).take(24), hours.times)
            assertEquals("the clock hour is the position on an ordinary day", n * 7 % 24, hours.indexAt(n * 7 % 24))
            assertEquals(23, hours.hourOf(23))
        }
        assertTrue("a day the answer does not hold has no hour", g.hoursOf(ChosenDay(first.plusDays(7), mumbai)).times.isEmpty())
        assertTrue("…nor a day before it", g.hoursOf(ChosenDay(first.minusDays(1), mumbai)).times.isEmpty())
        val noon = g.hoursOf(ChosenDay(first, mumbai)); assertEquals(23, noon.indexAt(24)); assertEquals("the midnight that ends the day stands on the last hour", 23, noon.hourOf(noon.indexAt(24)))
        // The day the clocks go forward in London has 23 hours and no 1 am: the scene's 1 am stands on the 2 am that took its place.
        val london = ZoneId.of("Europe/London"); val start = ZonedDateTime.of(2027, 3, 27, 0, 0, 0, 0, london).toEpochSecond()
        val spring = Grid(listOf(GridPoint(51.5, 0.0, emptyMap())), List(72) { start + it * 3600L }, 0)
        val lost = spring.hoursOf(ChosenDay(java.time.LocalDate.of(2027, 3, 28), london))
        assertEquals(23, lost.times.size); assertEquals(0, lost.indexAt(0)); assertEquals(1, lost.indexAt(1)); assertEquals("the scene's 1 am stands on the 2 am that took its place", 2, lost.hourOf(lost.indexAt(1)))
        val before = spring.hoursOf(ChosenDay(java.time.LocalDate.of(2027, 3, 27), london)); assertEquals(24, before.times.size); assertEquals(2, before.hourOf(before.indexAt(2)))
    }

    /** A refresh whose frames did not change keeps the old index — the same instance — so the playback loop and
     *  the scrubber never reset under the user's hand (S7 review note 1); the same frames on another host are a
     *  change, asked for where they are now served (S8 review note 4). */
    @Test fun aRefreshKeepsTheLoopWhenTheFramesDidNotChange() {
        val a = RadarIndex("https://tilecache.rainviewer.com", 100, listOf(RadarFrame(1, "/a")), emptyList(), 0)
        val b = RadarIndex("https://tilecache.rainviewer.com", 100, listOf(RadarFrame(1, "/a")), emptyList(), 5) // same frames, fetched later
        val c = RadarIndex("https://tilecache.rainviewer.com", 101, listOf(RadarFrame(1, "/a"), RadarFrame(2, "/b")), emptyList(), 0) // a new frame
        assertSame("the first index stands as it is", a, keptRadarIndex(null, a))
        assertSame(a, keptRadarIndex(a, null))
        assertSame("the same frames keep the same index", a, keptRadarIndex(a, b))
        assertSame("a changed frame swaps the index", c, keptRadarIndex(a, c))
        val elsewhere = b.copy(host = "https://tiles.example")
        assertSame("the same frames from another host swap it too", elsewhere, keptRadarIndex(a, elsewhere))
    }

    /** The index is asked for at once and then on the radar's own ten-minute rule, backing off after a failure as
     *  the rest of the app does (design 4.9, data/Store.kt Pacing). An answer that names no generated time is paced
     *  on the time it was fetched, so it is not asked for again every minute the map is open (S8 review note 3). */
    @Test fun theRadarIndexRefreshesOnThePacingRule() {
        val pacing = Pacing()
        val gen = 1_798_441_800_000L // the fixture index's generated time, in milliseconds
        assertTrue("the first ask goes out at once", pacing.due(null, gen))
        assertFalse("five minutes old is still fresh", pacing.due(gen, gen + 5 * 60_000L, Radar.FRESH))
        assertTrue("ten minutes old is stale, ask again", pacing.due(gen, gen + 10 * 60_000L, Radar.FRESH))
        pacing.failed(gen + 10 * 60_000L)
        assertFalse("a failure backs the ask off", pacing.due(gen, gen + 10 * 60_000L + 30_000L, Radar.FRESH))
        assertTrue("and the back-off passes", pacing.due(gen, gen + 10 * 60_000L + 60_000L, Radar.FRESH))
        val frames = listOf(RadarFrame(1, "/a"))
        val told = RadarIndex("https://tilecache.rainviewer.com", 1_798_441_800L, frames, emptyList(), gen + 327_000L)
        assertEquals("an index with its generated time is paced on it", gen, radarPacedOn(told))
        val untold = told.copy(generated = 0)
        assertEquals("one without it is paced on its fetch time", gen + 327_000L, radarPacedOn(untold))
        val p = Pacing()
        assertFalse("so five minutes after it is still fresh", p.due(radarPacedOn(untold), gen + 327_000L + 5 * 60_000L, Radar.FRESH))
        assertTrue("and ten minutes after it is asked for", p.due(radarPacedOn(untold), gen + 327_000L + 10 * 60_000L, Radar.FRESH))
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
