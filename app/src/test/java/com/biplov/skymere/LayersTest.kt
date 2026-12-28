package com.biplov.skymere

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.biplov.skymere.data.Air
import com.biplov.skymere.data.Grid
import com.biplov.skymere.data.GridHour
import com.biplov.skymere.data.GridPoint
import com.biplov.skymere.map.ArrowMark
import com.biplov.skymere.map.Bounds
import com.biplov.skymere.map.DayHours
import com.biplov.skymere.map.Layer
import com.biplov.skymere.map.Layers
import com.biplov.skymere.map.MapScreen
import com.biplov.skymere.map.Pixel
import com.biplov.skymere.map.TileCache
import com.biplov.skymere.map.drawWind
import java.time.Instant
import java.time.ZoneOffset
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
import java.io.IOException
import java.nio.file.Files
import java.time.Duration
import kotlin.math.cos

/** The unix time of the first hour of the test grids, an ordinary morning. */
private const val T0 = 1_700_000_000L

/** One hour of the grid, with only the fields a test names. */
private fun hour(temp: Double? = null, rain: Double? = null, wind: Double? = null, from: Double? = null, aqi: Int? = null) = GridHour(temp, rain, wind, from, aqi)

/** A one-place grid of [hours], one hour apart from [T0]. */
private fun grid(vararg hours: GridHour) = Grid(listOf(GridPoint(19.0, 72.8, hours.mapIndexed { i, h -> T0 + i * 3600L to h }.toMap())), hours.mapIndexed { i, _ -> T0 + i * 3600L }, 0L)

private fun alpha(c: Int) = (c ushr 24) and 0xFF

/** The layer painters: the colour of a known value in each layer, and that a missing value draws nothing (design section 6, row S6). */
class LayersTest {
    /** The temperature layer paints the ramp colour of the value, and the place with no temperature draws nothing. */
    @Test fun theTemperatureLayerPaintsTheRampColourAndNothingWhereTheValueIsMissing() {
        val g = grid(hour(temp = 22.0), hour())
        val marks = Layers.fills(g, T0, Layer.TEMPERATURE, { Pixel(30f, 40f) }, 24f)
        assertEquals("one square; the missing value draws nothing, never a zero", 1, marks.size)
        assertEquals(0xFFFFC86B.toInt(), marks[0].color) // 22 degrees is a stop of the ramp, the splash's warm
        assertEquals(Layers.tempColor(22.0), marks[0].color)
        assertEquals(24f, marks[0].side, 0f); assertEquals(30f, marks[0].x, 0f); assertEquals(40f, marks[0].y, 0f)
        assertEquals("the end stops stand for everything past them", 0xFF17375A.toInt(), Layers.tempColor(-60.0)); assertEquals(0xFFE07A66.toInt(), Layers.tempColor(90.0))
        assertEquals("the ramp runs cold to warm", alpha(Layers.tempColor(22.0)), 255)
        assertNotEquals("the colours of two temperatures differ", Layers.tempColor(0.0), Layers.tempColor(-20.0))
    }

    /** The rain layer leaves the map clear where it is not raining, and paints the app's blue by the amount. */
    @Test fun theRainLayerLeavesTheMapClearWhereItIsNotRaining() {
        val g = grid(hour(rain = 0.0), hour(rain = 5.0), hour())
        assertTrue("no rain leaves the map clear", Layers.fills(g, T0, Layer.RAIN, { Pixel(1f, 1f) }, 10f).isEmpty())
        val wet = Layers.fills(g, T0 + 3600, Layer.RAIN, { Pixel(1f, 1f) }, 10f)
        assertEquals("only the raining hour", 1, wet.size)
        assertEquals("the app's own blue", 0xFF14607F.toInt() and 0x00FFFFFF, wet[0].color and 0x00FFFFFF)
        assertTrue("translucent, so the tiles show through", alpha(wet[0].color) < 255)
        assertNull("no rain, no colour", Layers.rainColor(0.0)); assertNull(Layers.rainColor(-1.0))
        assertTrue("darker for more rain", alpha(Layers.rainColor(9.0)!!) > alpha(Layers.rainColor(1.0)!!))
    }

    /** The wind layer turns the arrow half a turn from where the wind comes from, and only where both the speed and the direction are known. */
    @Test fun theWindLayerTurnsTheArrowHalfATurnFromWhereTheWindComesFrom() {
        val g = grid(hour(wind = 10.0, from = 90.0), hour(wind = 10.0), hour(from = 90.0))
        val arrows = Layers.arrows(g, T0, { Pixel(5f, 5f) }, 20f)
        assertEquals("only the place with both the speed and the direction", 1, arrows.size)
        assertEquals("from the east, so the arrow goes west", 270.0, arrows[0].bearing, 0.0)
        assertEquals((20f * (0.35f + 0.65f * 10.0f / 50.0f)).toDouble(), arrows[0].length.toDouble(), 1e-3)
        assertEquals("past 50 km/h the arrow is as long as the cell", 20f, Layers.arrows(grid(hour(wind = 60.0, from = 0.0)), T0, { Pixel(0f, 0f) }, 20f)[0].length, 0f)
        assertEquals("from the north, so the arrow goes south", 180.0, Layers.arrows(grid(hour(wind = 5.0, from = 0.0)), T0, { Pixel(0f, 0f) }, 20f)[0].bearing, 0.0)
    }

    /** The air layer paints the six colours of the United States index, in the bands [Air.band] names, and nothing where the index is missing. */
    @Test fun theAirLayerPaintsTheBandsOfTheUnitedStatesIndex() {
        assertEquals(0xFF00E400.toInt(), Layers.aqiColor(50)); assertEquals(0xFFFFFF00.toInt(), Layers.aqiColor(51))
        assertEquals(0xFFFF7E00.toInt(), Layers.aqiColor(150)); assertEquals(0xFFFF0000.toInt(), Layers.aqiColor(151))
        assertEquals(0xFF99004C.toInt(), Layers.aqiColor(300)); assertEquals(0xFF7E0023.toInt(), Layers.aqiColor(301))
        val g = grid(hour(aqi = 107), hour())
        val marks = Layers.fills(g, T0, Layer.AIR, { Pixel(2f, 3f) }, 12f)
        assertEquals("the missing index draws nothing", 1, marks.size)
        assertEquals("Unhealthy for sensitive groups", Air.band(107)); assertEquals(Layers.aqiColor(107), marks[0].color)
    }

    /** An hour the service has nothing near draws nothing, as the house rule asks. */
    @Test fun anHourTheServiceHasNothingNearDrawsNothing() {
        val g = grid(hour(temp = 5.0))
        assertTrue(Layers.fills(g, T0 + 7200, Layer.TEMPERATURE, { Pixel(0f, 0f) }, 10f).isEmpty())
        assertTrue(Layers.arrows(g, T0 + 7200, { Pixel(0f, 0f) }, 10f).isEmpty())
    }

    /** The cell side comes from the grid's own spacing, and the resolution note (watchpoint 8) from the width of the view. */
    @Test fun theCellSideComesFromTheGridAndTheNoteFromTheWidthOfTheView() {
        val two = Grid(listOf(GridPoint(0.0, 0.0, emptyMap()), GridPoint(0.0, 1.0, emptyMap())), emptyList(), 0)
        assertEquals("the side comes from the grid's own spacing", 50f, Layers.cellSide(two) { if (it.lon == 0.0) Pixel(0f, 0f) else Pixel(50f, 0f) }!!)
        assertNull("a single point has no neighbour", Layers.cellSide(Grid(listOf(GridPoint(0.0, 0.0, emptyMap())), emptyList(), 0)) { Pixel(0f, 0f) })
        assertEquals("Model values, about 11 km apart", Layers.resolutionNote(Bounds(19.10, 19.00, 72.80, 72.85)))
        assertNull("as wide as the models, no note", Layers.resolutionNote(Bounds(19.10, 19.00, 72.30, 73.30)))
    }
}

/** The map page of S6: the choices and the hour bar described for the screen reader (watchpoint 11), the resolution line (watchpoint 8), and the taps going to the page. */
@RunWith(RobolectricTestRunner::class) @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(sdk = [35], qualifiers = PHONE)
class MapScreenTest {
    @get:Rule val ui = createEmptyComposeRule()
    private var act: ActivityController<*>? = null
    @After fun close() { act?.pause()?.stop()?.destroy(); act = null }

    /** A view of Mumbai about 5 km across, closer in than the models are. */
    private val narrow = Bounds(19.10, 19.00, 72.80, 72.85)

    private fun show(grid: Grid?, layer: Layer? = null, hour: Int = 0, view: Bounds = narrow, onLayer: (Layer?) -> Unit = {}, onHour: (Int) -> Unit = {}) {
        act?.pause()?.stop()?.destroy() // one window at a time, so a test that shows twice does not see the first page
        val s = Robolectric.buildActivity(ComponentActivity::class.java).setup(); act = s
        // The tile fetch throws, so no test opens the network: the tiles stand in as placeholders and the layers draw over them.
        s.get().setContent { MapScreen(view, 12, TileCache(Files.createTempDirectory("mapscreen").toFile(), { throw IOException("no network in tests") }), grid, grid, grid?.let { DayHours(Instant.ofEpochSecond(T0).atZone(ZoneOffset.UTC).toLocalDate(), it.times, ZoneOffset.UTC) }, hour, layer, onLayer, onHour, {}) }
        ui.waitForIdle(); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(25)); ui.waitForIdle()
    }

    /** A grid of 25 places with weather and air at the first hour, three hours long. */
    private val grid = Grid(
        List(25) { i -> GridPoint(19.0 + (i / 5) * 0.02, 72.8 + (i % 5) * 0.02, mapOf(T0 to hour(temp = 24.0 - i, rain = 2.0, wind = 8.0, from = 270.0, aqi = 60))) },
        List(3) { T0 + it * 3600L }, 0,
    )

    /** Every chip and the hour bar are described, as watchpoint 11 and the house rule ask, and a chip's tap goes to the page. */
    @Test fun theChoicesAndTheHourBarAreDescribedAndTheirTapsGoToThePage() {
        val chosen = ArrayList<Layer?>(); val hours = ArrayList<Int>()
        show(grid, Layer.TEMPERATURE, onLayer = { chosen += it }, onHour = { hours += it })
        ui.onNodeWithContentDescription("Temperature layer, shown").assertIsDisplayed()
        ui.onNodeWithContentDescription("Rain layer, tap to show").assertExists().performClick()
        ui.onNodeWithContentDescription("No layer, tap to show").assertExists().performClick()
        ui.onNodeWithContentDescription("Hour of the day, 14 November, hour 1 of 3. Drag or tap to choose the hour.").assertExists()
        assertEquals(listOf<Layer?>(Layer.RAIN, null), chosen)
    }

    /** The resolution line of watchpoint 8 stands on the narrow view, where the map looks more exact than the models are, and not on a wide one. */
    @Test fun theResolutionNoteStandsWhenTheViewIsCloserInThanTheModels() {
        show(grid)
        ui.onNodeWithText("Model values, about 11 km apart").assertIsDisplayed()
        show(grid, view = Bounds(19.10, 19.00, 72.30, 73.30))
        ui.onAllNodesWithText("Model values, about 11 km apart").assertCountEquals(0)
    }
}

/** The wind arrows as drawn on screen (S6 fix 1): the head's ink lies behind the tip with none beyond it, and the arrows for wind from the north and from the south mirror each other. */
@RunWith(RobolectricTestRunner::class) @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(sdk = [35], qualifiers = PHONE)
class WindArrowTest {
    @get:Rule val ui = createEmptyComposeRule()
    private var act: ActivityController<*>? = null
    @After fun close() { act?.pause()?.stop()?.destroy(); act = null }

    private val paper = 0xFFF3F0E8.toInt()

    /** Two arrows of the layers' own painter: wind from the north at (200, 300), pointing south, and from the south at (200, 700), pointing north. */
    private val marks = Layers.arrows(
        Grid(listOf(GridPoint(0.0, 0.0, mapOf(T0 to hour(wind = 20.0, from = 0.0))), GridPoint(0.0, 1.0, mapOf(T0 to hour(wind = 20.0, from = 180.0)))), List(1) { T0 }, 0L),
        T0, { if (it.lon == 0.0) Pixel(200f, 300f) else Pixel(200f, 700f) }, 200f,
    )

    /** The picture of a screen holding only the arrows, drawn the way MapDrawTest draws it. */
    private fun shot(): Bitmap {
        val s = Robolectric.buildActivity(ComponentActivity::class.java).setup(); act = s
        s.get().setContent { Canvas(Modifier.fillMaxSize().background(Color(paper))) { drawWind(marks) } }
        ui.waitForIdle(); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(25)); ui.waitForIdle()
        val v = s.get().window.decorView; val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888); v.draw(AndroidCanvas(b)); return b
    }

    /** True when the pixel is arrow rather than paper, past the antialiasing of the edge. */
    private fun ink(b: Bitmap, x: Int, y: Int): Boolean {
        val p = b.getPixel(x, y)
        return Math.abs(((p shr 16) and 255) - 0xF3) + Math.abs(((p shr 8) and 255) - 0xF0) + Math.abs((p and 255) - 0xE8) > 24
    }

    /** The count of ink pixels in a window of the picture. */
    private fun inkCount(b: Bitmap, x0: Int, x1: Int, y0: Int, y1: Int): Int {
        var n = 0; for (y in y0..y1) for (x in x0..x1) if (ink(b, x, y)) n++; return n
    }

    /** The rows of the picture that hold ink in the arrows' column, split into the two arrows at the middle of the screen, so the probes need not know where the window put the content. */
    private fun inkRows(b: Bitmap): Pair<List<Int>, List<Int>> {
        val upper = ArrayList<Int>(); val lower = ArrayList<Int>()
        for (y in 0 until b.height) {
            var has = false; for (x in 120 until 280) if (ink(b, x, y)) { has = true; break }
            if (has) { if (y < 520) upper += y else lower += y }
        }
        return upper to lower
    }

    /** The y of the widest row of ink in a window, the row the head fans out on. */
    private fun widestRow(b: Bitmap, x0: Int, x1: Int, y0: Int, y1: Int): Int {
        var best = y0; var bestWidth = -1
        for (y in y0..y1) {
            var min = -1; var max = -1
            for (x in x0..x1) if (ink(b, x, y)) { if (min < 0) min = x; max = x }
            if (min >= 0 && max - min > bestWidth) { bestWidth = max - min; best = y }
        }
        return best
    }

    /** The arrow for wind from the north points south, with the head's ink behind its tip and none beyond it (S6 fix 1). */
    @Test fun theArrowheadInkLiesBehindTheTipAndNoneBeyondIt() {
        assertEquals("wind from the north goes south", 180.0, marks[0].bearing, 0.0)
        val b = shot(); val (upper, _) = inkRows(b); val len = marks[0].length
        // The tail of the arrow is the plain end of the shaft in any version, so the tip lies one length and a round cap below the top of the tail's ink.
        val tip = upper.first() + len + len / 7f / 2f
        assertEquals("no ink beyond the tip, past the stroke's own cap", 0, inkCount(b, 150, 250, (tip + 18).toInt(), (tip + 90).toInt()))
        assertTrue("ink behind the tip, the shaft and the head", inkCount(b, 150, 250, (tip - 60).toInt(), (tip - 18).toInt()) > 0)
        assertTrue("the head fans out behind the tip, not beyond it", widestRow(b, 120, 280, upper.first(), upper.last()) < tip)
    }

    /** Wind from the north and from the south draw mirrored arrows: each head behind its own tip, on opposite sides of it (S6 fix 1). */
    @Test fun windFromTheNorthAndFromTheSouthDrawMirroredArrows() {
        assertEquals("wind from the south goes north", 360.0, marks[1].bearing, 0.0)
        val b = shot(); val (upper, lower) = inkRows(b); val len = marks[0].length
        // The tails are the plain ends of the shafts in any version, so each tip lies one length and a round cap from the far end of its tail's ink.
        val tipA = upper.first() + len + len / 7f / 2f; val tipB = lower.last() - len - len / 7f / 2f
        val wideA = widestRow(b, 120, 280, upper.first(), upper.last()).toFloat(); val wideB = widestRow(b, 120, 280, lower.first(), lower.last()).toFloat()
        assertTrue("the southward arrow's head lies above its tip", wideA < tipA)
        assertTrue("the northward arrow's head lies below its tip", wideB > tipB)
        assertEquals("no ink beyond the northward arrow's tip", 0, inkCount(b, 150, 250, (tipB - 90).toInt(), (tipB - 18).toInt()))
        val behindA = tipA - wideA; val behindB = wideB - tipB
        assertTrue("the two heads lie the same distance behind their tips, mirrored", behindA > 15 && behindB > 15 && Math.abs(behindA - behindB) < 15)
    }
}