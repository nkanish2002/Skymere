package com.biplov.skymere

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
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
import com.biplov.skymere.map.Bounds
import com.biplov.skymere.map.Layer
import com.biplov.skymere.map.Layers
import com.biplov.skymere.map.MapScreen
import com.biplov.skymere.map.Pixel
import com.biplov.skymere.map.TileCache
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
        s.get().setContent { MapScreen(view, 12, TileCache(Files.createTempDirectory("mapscreen").toFile(), { throw IOException("no network in tests") }), grid, grid, hour, layer, onLayer, onHour, {}) }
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
        ui.onNodeWithContentDescription("Hour of the day, hour 1 of 3. Drag or tap to choose the hour.").assertExists()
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