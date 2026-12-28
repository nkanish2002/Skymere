package com.biplov.skymere

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.biplov.skymere.BuildConfig
import com.biplov.skymere.data.*
import com.biplov.skymere.map.Bounds
import com.biplov.skymere.map.Geo
import com.biplov.skymere.map.TileXY
import com.biplov.skymere.map.RADAR_TICK_MS
import com.biplov.skymere.map.RadarLayer
import com.biplov.skymere.map.RadarPlayback
import com.biplov.skymere.map.RadarTiles
import com.biplov.skymere.map.TileLoader
import com.biplov.skymere.map.coverageSaysNoRadar
import org.json.JSONException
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
import java.io.File
import java.nio.file.Files
import java.time.Duration

/** The radar index, its tile addresses under the zoom-7 cap, the MAP_RADAR tripwire, and the store's copy of the last index (design 2.2, 4.9, watchpoint 3). */
class RadarTest {
    private fun real(name: String) = javaClass.getResource("/api/$name.json")!!.readText()

    /** About 60 km across Mumbai, as the grid tests use it; the wide view spans most of the world's width. */
    private val mumbai = Bounds(19.35, 18.80, 72.57, 73.17)
    private val wide = Bounds(Geo.MAX_LAT, -Geo.MAX_LAT, -20.0, 60.0)

    /** The saved index, captured LIVE=1 once as LiveCheck does: thirteen frames of the past two hours in steps of ten minutes, and no nowcast issued. */
    @Test fun readsTheSavedIndex() {
        val index = Radar.parse(real("radar-maps"), 123L)
        assertEquals("https://tilecache.rainviewer.com", index.host)
        assertEquals(1798442127L, index.generated)
        assertEquals(123L, index.fetchedAt)
        assertEquals("the past two hours, nothing invented", 13, index.past.size)
        assertTrue("no nowcast issued", index.nowcast.isEmpty())
        assertEquals("the frames to play are the past", index.past, index.frames)
        assertEquals("ten minutes apart", 600L, index.frames.zipWithNext().minOf { (a, b) -> b.time - a.time })
        assertEquals("two hours across", 7200L, index.frames.last().time - index.frames.first().time)
        assertEquals("the newest frame is the one that stands still", index.frames.last(), index.latest)
        assertTrue(index.frames.all { it.time > 0 && it.path.startsWith("/v2/radar/") })
    }

    /** The tile addresses in the form the service documents (design 4.9), with no key anywhere: size 512, Universal Blue, and the coverage tile beside them. */
    @Test fun tileAddressesFollowTheDocumentationAndCarryNoKey() {
        val index = Radar.parse(real("radar-maps"))
        val frame = index.frames[3]
        val tile = Radar.tileUrl(index, frame, 7, 40, 50)!!
        assertEquals("https://tilecache.rainviewer.com${frame.path}/512/7/40/50/2/1_1.png", tile)
        val coverage = Radar.coverageUrl(index, 7, 40, 50)!!
        assertEquals("https://tilecache.rainviewer.com/v2/coverage/0/512/7/40/50/0/0_0.png", coverage)
        assertFalse(tile.contains("key", ignoreCase = true)); assertFalse(coverage.contains("key", ignoreCase = true))
        assertEquals("a column wraps around the map, as the base tiles' do", Radar.tileUrl(index, frame, 7, Geo.tilesPerSide(7) + 3, 1), Radar.tileUrl(index, frame, 7, 3, 1))
        assertNull("a row off the map", Radar.tileUrl(index, frame, 7, 3, Geo.tilesPerSide(7)))
        assertNull("a negative zoom", Radar.tileUrl(index, frame, -1, 0, 0))
    }

    /** The zoom-7 cap: past it the server has no tile, so no zoom-8 address is built; the view is covered by the zoom-7 tiles enlarged to fit, and the caption says the radar is model-scale (design 4.9, review fix 2). */
    @Test fun pastTheZoomLimitTheZoomSevenTilesCoverTheViewEnlarged() {
        val index = Radar.parse(real("radar-maps")); val frame = index.frames.first()
        assertNull("a radar tile past the server's limit", Radar.tileUrl(index, frame, 8, 0, 0))
        assertNull("a coverage tile past the server's limit", Radar.coverageUrl(index, 8, 0, 0))
        assertEquals("the radar draws from zoom 7 past the limit", 7, Radar.zoomFor(8))
        assertEquals("every zoom-seven tile that covers the view", Geo.tilesCovering(mumbai, 7), Radar.tilesFor(mumbai, 8))
        assertEquals("the coverage tile is the one at the middle of the view, at zoom 7", Geo.tileOf((mumbai.north + mumbai.south) / 2.0, mumbai.west + mumbai.lonSpan / 2.0, 7), Radar.coverageFor(mumbai, 8))
        assertEquals("Radar is model-scale here", Radar.caption(8, true))
        assertEquals(Radar.MODEL_SCALE, Radar.caption(9, null))
        assertEquals("no radar coverage outranks the model-scale note", Radar.NO_DATA, Radar.caption(8, false))
        assertNull("the limit itself draws", Radar.caption(7, true))
        assertEquals("where the coverage mask says no radar", "Radar coverage", Radar.caption(7, false))
        assertNull("coverage not yet known draws no caption", Radar.caption(7, null))
    }

    /** The tripwire: with the flag off no radar address is built and no request is made, which is what lets a public or paid build shed RainViewer (design 2.2, watchpoint 3, decision 9.4). */
    @Test fun withTheFlagOffNoRadarAddressIsBuiltAndNoRequestIsMade() {
        val index = Radar.parse(real("radar-maps")); val frame = index.frames.first()
        assertNull(Radar.tileUrl(index, frame, 5, 3, 3, on = false))
        assertNull(Radar.coverageUrl(index, 5, 3, 3, on = false))
        assertNull(Radar.tilesFor(mumbai, 5, on = false))
        assertNull(Radar.coverageFor(mumbai, 5, on = false))
        val asked = ArrayList<String>()
        assertNull("no request at all", Radar.fetch({ asked += it; "" }, on = false))
        assertTrue(asked.isEmpty())
        assertTrue("this personal build carries the radar by default", Radar.enabled)
        assertTrue(BuildConfig.MAP_RADAR)
    }

    /** A text that is no index is an error, and frames the answer leaves unusable are left out, never invented. */
    @Test fun badAnswersAreErrorsAndUnusableFramesAreLeftOut() {
        for (bad in listOf("", "not json", "{}", """{"host":"https://tile.rainviewer.com"}""", """{"radar":{"past":[]}}""", """{"host":"http://tile.rainviewer.com","radar":{}}""")) {
            try { Radar.parse(bad); fail("no index: $bad") } catch (e: JSONException) { /* as any answer that is not one */ }
        }
        val partial = Radar.parse("""{"host":"https://tile.rainviewer.com","generated":5,"radar":{"past":[{"time":100,"path":"/v2/radar/a"},{"time":200},{"path":"/v2/radar/b"},{"time":0,"path":"/v2/radar/c"},{"time":300,"path":"no-slash"}],"nowcast":[{"time":400,"path":"/v2/nowcast/d"}]}}""")
        assertEquals("only the whole frame survives", listOf(RadarFrame(100, "/v2/radar/a")), partial.past)
        assertEquals(listOf(RadarFrame(400, "/v2/nowcast/d")), partial.nowcast)
        assertEquals("the nowcast is the newest", RadarFrame(400, "/v2/nowcast/d"), partial.latest)
        val empty = Radar.parse("""{"host":"https://tile.rainviewer.com","radar":{"past":[],"nowcast":[]}}""")
        assertTrue(empty.frames.isEmpty()); assertNull("no frame, nothing stands still", empty.latest)
    }

    /** A view asks for every radar tile that covers it, not a strip of the first four as an earlier cut left it (review fix 2); a wide view asks for many, a city view for a tile or two. */
    @Test fun aViewAsksForEveryRadarTileThatCoversIt() {
        val tiles = Radar.tilesFor(wide, 5)!!
        assertEquals("every tile that covers the wide view", Geo.tilesCovering(wide, 5), tiles)
        assertTrue("more than the old strip of four", tiles.size > 4)
        assertTrue("every tile is on the map", tiles.all { it.x in 0 until Geo.tilesPerSide(5) && it.y in 0 until Geo.tilesPerSide(5) })
        assertTrue("the wide view is covered whole", coversView(tiles, wide, 5))
        assertEquals("the coverage tile is the one at the middle of the view", Geo.tileOf((wide.north + wide.south) / 2.0, wide.west + wide.lonSpan / 2.0, 5), Radar.coverageFor(wide, 5))
        val city = Radar.tilesFor(mumbai, 7)!!
        assertTrue("a city view is a tile or two at the radar's limit", city.isNotEmpty() && city.size <= 4)
        assertTrue("the city view is covered whole", coversView(city, mumbai, 7))
    }

    /** A phone view at zoom 11 — about the width of a city — is covered whole by the zoom-seven tiles, every one of them asked for, not a strip and not nothing (design 4.9, review fix 2). */
    @Test fun aPhoneViewAtZoomElevenIsCoveredByTheZoomSevenTiles() {
        // About what a 1080x2400 phone screen shows at zoom 11: a city three-quarters of a degree across.
        val view = Bounds(19.35, 18.80, 72.57, 73.31)
        val tiles = Radar.tilesFor(view, 11)!!
        assertEquals("the radar draws from zoom 7", 7, Radar.zoomFor(11))
        assertEquals("every zoom-seven tile that covers the view", Geo.tilesCovering(view, 7), tiles)
        assertTrue("the tiles cover the view whole", coversView(tiles, view, 7))
    }

    /** True when [tiles] holds the tile of every sampled point of [view] at [zoom], so the view is covered whole and not by a strip. */
    private fun coversView(tiles: List<TileXY>, view: Bounds, zoom: Int): Boolean {
        for (i in 0..4) for (j in 0..4) {
            val lat = view.north + (view.south - view.north) * (i + 0.5) / 5.0
            val lon = view.west + view.lonSpan * (j + 0.5) / 5.0
            if (Geo.tileOf(lat, lon, zoom) !in tiles) return false
        }
        return true
    }

    /** The store keeps the last index in its own form — the time of the fetch on the first line — reads it back whole, counts a damaged file as missing, and leaves it alone when places come and go, since no place owns it. */
    @Test fun theStoreKeepsTheLastIndexAndTidyLeavesItAlone() {
        val dir = Files.createTempDirectory("radar").toFile(); val s = Store(dir)
        val text = real("radar-maps")
        assertNull(s.radar())
        s.saveRadar(text, 1_700_000_000_000)
        assertEquals("the time of the fetch, then the service's own words", "1700000000000\n", File(dir, "radar.json").readText().substring(0, 14))
        assertEquals(Radar.parse(text, 1_700_000_000_000), Store(dir).radar())
        File(dir, "radar.json").writeText("1700000000000\n{")
        assertNull("a cut-off file counts as missing", Store(dir).radar())
        s.saveRadar(text, 1)
        s.tidy(setOf(7L)); assertTrue("tidy leaves it alone", File(dir, "radar.json").exists())
        s.forget(7); assertTrue("forget leaves it alone", File(dir, "radar.json").exists())
        dir.deleteRecursively()
    }

    /** With the flag on the index is asked for at its one address, and a service that cannot be reached throws as the rest of the app throws, so the layer draws nothing and says so (design 4.7). */
    @Test fun aFetchFailureIsTheAppSOwnFailure() {
        try { Radar.fetch({ throw ServiceException(Trouble.UNREACHABLE) }); fail("unreachable") } catch (e: ServiceException) { assertEquals(Trouble.UNREACHABLE, e.trouble) }
        val asked = ArrayList<String>()
        assertEquals("answer", Radar.fetch({ asked += it; "answer" }))
        assertEquals(listOf(Radar.INDEX_URL), asked)
        assertFalse("no key, the service needs none", Radar.INDEX_URL.contains("key", ignoreCase = true))
        assertEquals("the index is fresh for ten minutes", 600_000L, Radar.FRESH)
    }

    /** The radar's own time, since it does not follow the map's chosen hour (design 4.9). */
    @Test fun theRadarShowsItsOwnTime() {
        val frame = RadarFrame(1000L, "/v2/radar/a")
        assertEquals("Radar, just now", Radar.ageText(frame, 1000L * 1000))
        assertEquals("Radar, 10 minutes ago", Radar.ageText(frame, 1000L * 1000 + 10 * 60_000))
        assertEquals("Radar, 2 h ago", Radar.ageText(frame, 1000L * 1000 + 2 * 3_600_000))
        assertEquals("Radar, 2 days ago", Radar.ageText(frame, 1000L * 1000 + 2 * 86_400_000))
    }

    /** The playback state: it opens on the newest frame, steps and loops when playing, and stands still when not (design 4.9). */
    @Test fun thePlaybackStepsAndLoopsAndStandsStill() {
        val frames = List(13) { RadarFrame(1_000L + it * 600L, "/v2/radar/$it") }
        val play = RadarPlayback(frames)
        assertEquals("the map opens on the present", frames.last(), play.frame)
        assertEquals("stopped, the frame does not step", frames.last(), play.tick())
        assertEquals(frames.lastIndex, play.selected)
        play.playing = true
        assertEquals("a tick loops back to the oldest", frames.first(), play.tick()); assertEquals(0, play.selected)
        play.select(5); assertEquals(5, play.selected)
        play.select(99); assertEquals("cut back to the last", frames.lastIndex, play.selected)
        play.select(-3); assertEquals("cut back to the first", 0, play.selected)
        val still = RadarPlayback.still(frames)
        assertFalse("with the animations off nothing plays", still.playing)
        assertEquals("the newest frame stands still", frames.last(), still.frame)
        assertTrue(RadarPlayback.still(emptyList<RadarFrame>()).frame == null)
    }
}

/** The radar layer on screen: the credit the terms ask for, the scrubber and play control described, the caption past the zoom limit, and the newest frame standing still when the animations are off (design 4.9, watchpoint 3 and 11). */
@RunWith(RobolectricTestRunner::class) @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(sdk = [35], qualifiers = PHONE)
class RadarLayerTest {
    @get:Rule val ui = createEmptyComposeRule()
    private var act: ActivityController<*>? = null
    @After fun close() { act?.pause()?.stop()?.destroy(); act = null }

    /** The saved index, as captured LIVE=1: thirteen frames, the newest at unix second 1798441800. */
    private val index = Radar.parse(javaClass.getResource("/api/radar-maps.json")!!.readText(), 1_798_442_127_000L)

    /** The colour of the tile the enlarged-draw test draws, so its ink can be told from the paper. */
    private val RED = 0xFFCC3344.toInt()
    /** The colour of the tile east of RED's in the grid-alignment test, so the edge between two tiles shows. */
    private val BLUE = 0xFF3344CC.toInt()

    /** The view every showing uses: Mumbai, straddling the zoom-7 tiles 89 and 90 either side of 73.125 E. */
    private val VIEW = Bounds(19.35, 18.80, 72.57, 73.17)

    private fun show(zoom: Int, animated: Boolean? = null, index: RadarIndex? = this.index, onCredit: () -> Unit = {}, tileBytes: (String) -> ByteArray? = { null }) {
        act?.pause()?.stop()?.destroy() // one window at a time, so a test that shows twice does not see the first page
        val s = Robolectric.buildActivity(ComponentActivity::class.java).setup(); act = s
        // The tile fetch returns nothing by default, so no test opens the network; the enlarged-draw test hands it bytes to draw.
        s.get().setContent { RadarLayer(VIEW, zoom, index, RadarTiles(Files.createTempDirectory("radarlayer").toFile(), tileBytes), onCredit, animated = animated, now = 1_798_442_127_000L) }
        ui.waitForIdle(); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(25)); ui.waitForIdle()
    }

    /** The coverage tile says "no radar here" when its middle is black, and unknown says nothing (design 4.9). */
    @Test fun theCoverageTileTellsNoRadarFromNotRaining() {
        assertNull(coverageSaysNoRadar(null))
        assertEquals(true, coverageSaysNoRadar(android.graphics.Bitmap.createBitmap(8, 8, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.BLACK) }))
        assertEquals(false, coverageSaysNoRadar(android.graphics.Bitmap.createBitmap(8, 8, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.WHITE) }))
    }

    /** The credit RainViewer asks for rides along whenever the radar is on, and its tap goes to the page (design 4.8, watchpoint 11). */
    @Test fun theCreditRidesAlongAndItsTapGoesToThePage() {
        val tapped = ArrayList<Unit>()
        show(6, onCredit = { tapped += Unit })
        ui.onNodeWithText("Weather data by RainViewer").assertIsDisplayed()
        ui.onNodeWithContentDescription("Weather data by RainViewer, tap to open rainviewer.com").assertExists().performClick()
        assertEquals(1, tapped.size)
    }

    /** The scrubber and the play control are described for the screen reader, and the layer opens on the newest frame (watchpoint 11, design 4.9). */
    @Test fun theScrubberAndThePlayControlAreDescribed() {
        show(6, animated = true)
        ui.onNodeWithContentDescription("Radar frame, frame 13 of 13. Drag or tap to choose the frame.").assertIsDisplayed()
        ui.onNodeWithContentDescription("Play the radar loop, tap to play").assertExists().performClick()
        ui.onNodeWithContentDescription("Pause the radar loop, tap to pause").assertExists()
        ui.onNodeWithText("Radar, 5 minutes ago").assertIsDisplayed()
    }

    /** The play toggle drives the ticker: the frame steps off the newest one it opened on, the loop runs on and
     *  stands back on it, and toggle-off stops it standing (design 4.9, review fix 1). */
    @Test fun thePlayToggleDrivesTheTicker() {
        show(6, animated = true)
        ui.onNodeWithContentDescription("Radar frame, frame 13 of 13. Drag or tap to choose the frame.").assertIsDisplayed()
        ui.mainClock.autoAdvance = false // step the ticker by hand, in virtual time
        ui.onNodeWithContentDescription("Play the radar loop, tap to play").performClick()
        // The toggle drives the ticker: the frame steps off the newest one the layer opened on.
        until("the frame to step off the newest") { shownFrame() != 13 }
        // The loop runs on and stands back on the newest frame, the start it set from.
        until("the loop to stand on the newest again") { shownFrame() == 13 }
        // Toggle-off stops the ticker, so the frame stands where the loop left it.
        ui.onNodeWithContentDescription("Pause the radar loop, tap to pause").performClick()
        settle()
        val stood = shownFrame()
        repeat(6) { ui.mainClock.advanceTimeBy(RADAR_TICK_MS); settle() }
        assertEquals("toggle-off stops the ticker", stood, shownFrame())
    }

    /** The frame the scrubber stands on, as the screen reader describes it. */
    private fun shownFrame(): Int =
        (1..13).lastOrNull { ui.onAllNodesWithContentDescription("Radar frame, frame $it of 13. Drag or tap to choose the frame.").fetchSemanticsNodes().isNotEmpty() } ?: 0

    /** Steps virtual time on a tick at a time until [cond] holds, the ticker's delays falling due as it goes. */
    private fun until(what: String, cond: () -> Boolean) {
        repeat(60) { ui.mainClock.advanceTimeBy(RADAR_TICK_MS); settle(); if (cond()) return }
        fail("waited for $what")
    }

    /** Lets the recompositions and the ticker's resumed steps settle before the next step. */
    private fun settle() { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)); ui.waitForIdle() }

    /** Past zoom 7 the server has no tile, so the layer draws the zoom-seven tiles enlarged over the whole view, smoothly, and says the radar is model-scale (design 4.9, review fix 2). */
    @Test fun pastTheZoomLimitTheRadarDrawsEnlargedAndSaysSo() {
        show(11, animated = false, tileBytes = { solidPng(RED) })
        ui.onNodeWithText("Radar is model-scale here").assertIsDisplayed()
        // The enlarged tile covers the whole view, so its colour is at the top and the bottom, not a strip and not nothing.
        val a = act!!.get() as ComponentActivity
        untilDrawn("the enlarged tile") {
            val b = shot(a)
            rowHasColor(b, 40) && rowHasColor(b, b.height - 200)
        }
    }

    /** A solid PNG of [color], as the tile fetch carries bytes; the enlarged-draw test draws it over the view. */
    private fun solidPng(color: Int): ByteArray {
        val b = android.graphics.Bitmap.createBitmap(8, 8, android.graphics.Bitmap.Config.ARGB_8888); b.eraseColor(color)
        val out = java.io.ByteArrayOutputStream(); b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out); return out.toByteArray()
    }

    /** The picture of the screen, as [MapDrawTest] and [ScreenTest] draw it. */
    private fun shot(a: ComponentActivity): android.graphics.Bitmap {
        val v = a.window.decorView; val b = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888); v.draw(android.graphics.Canvas(b)); return b
    }

    /** True when the row at [y] holds the tile colour anywhere, so the enlarged tile reaches that far down the view. */
    private fun rowHasColor(b: android.graphics.Bitmap, y: Int): Boolean {
        val row = IntArray(b.width); b.getPixels(row, 0, b.width, 0, y, b.width, 1)
        return row.any { it == RED }
    }

    /** True when any pixel of the picture is [color], so a layer that should draw nothing can be checked over the whole view. */
    private fun hasColor(b: android.graphics.Bitmap, color: Int): Boolean {
        val px = IntArray(b.width * b.height); b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        return px.contains(color)
    }

    /** Waits for the tile loader's threads, which run for real, while the main looper is kept turning. */
    private fun untilDrawn(what: String, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < end) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(25)); ui.waitForIdle(); if (cond()) return; Thread.sleep(10) }
        fail("waited for $what")
    }

    /** Past zoom 7 the enlarged zoom-7 tiles sit on the base map's own grid, pinned to the camera-zoom tile holding the view's north-west corner as [MapCanvas] pins its tiles, so the radar's edge at 73.125 E, between zoom-7 tiles 89 and 90, lands on the base map's own 73.125 E tile edge (design 4.9). */
    @Test fun theEnlargedRadarSitsOnTheBaseMapGrid() {
        val z = 11
        // The zoom-7 tiles either side of 73.125 E, drawn in two colours so the edge between them shows on screen.
        val west = Geo.tileOf(19.0, 73.125 - 0.001, Radar.MAX_ZOOM).x
        show(z, animated = false, tileBytes = { solidPng(if (it.contains("/${Radar.MAX_ZOOM}/$west/")) RED else BLUE) })
        val a = act!!.get() as ComponentActivity
        untilDrawn("the enlarged tiles") { rowHasColor(shot(a), 200) }
        val b = shot(a)
        // A row below the caption at the top, so only tile ink is read.
        val row = IntArray(b.width); b.getPixels(row, 0, row.size, 0, 200, row.size, 1)
        // The base map's own 73.125 E edge: the camera-zoom tile whose west edge it is, placed as MapCanvas places a tile, from the camera-zoom tile holding the view's north-west corner.
        val baseEdge = Math.floorMod(Geo.tileOf(19.0, 73.125, z).x - Geo.tileOf(VIEW.north, VIEW.west, z).x, Geo.tilesPerSide(z)) * TileLoader.TILE_PX
        val radarEdge = row.indexOfFirst { it == BLUE }
        assertEquals("the radar's 73.125 E edge sits on the base map's", baseEdge, radarEdge)
        assertTrue("west of the edge is the western tile alone", row.take(radarEdge).all { it == RED })
    }

    /** With Android's animations off the newest frame stands still and there is nothing to play (design 4.9). */
    @Test fun withTheAnimationsOffTheNewestFrameStandsStill() {
        show(6, animated = false)
        ui.onAllNodesWithText("Play").assertCountEquals(0)
        ui.onNodeWithContentDescription("Radar frame, frame 13 of 13. Drag or tap to choose the frame.").assertIsDisplayed()
        ui.onNodeWithText("Weather data by RainViewer").assertExists()
    }

    /** Without an index nothing is drawn and nothing is offered, since frames are never invented (design 4.7); with the flag off no index is ever built (design 2.2), so past zoom 7 the model-scale caption stays off as well. */
    @Test fun withoutAnIndexNothingIsDrawnOrOffered() {
        show(6, index = null)
        ui.onAllNodesWithText("Weather data by RainViewer").assertCountEquals(0)
        ui.onAllNodesWithContentDescription("Play the radar loop, tap to play").assertCountEquals(0)
        ui.onAllNodesWithText("Radar, 5 minutes ago").assertCountEquals(0)
        // Past zoom 7 without an index: no caption over the view, and no tile ink although the fetch would answer.
        show(11, index = null, tileBytes = { solidPng(RED) })
        ui.onAllNodesWithText("Radar is model-scale here").assertCountEquals(0)
        assertFalse("nothing is drawn", hasColor(shot(act!!.get() as ComponentActivity), RED))
    }
}