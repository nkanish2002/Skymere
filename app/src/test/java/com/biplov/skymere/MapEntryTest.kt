package com.biplov.skymere

// S9 — the entry (design section 5, "Opening the map", and the S9 row of section 6): the city menu's
// "Map of the weather" line sets the App's mapOpen state, and the credits page names the map's sources and
// what the map lets leave the phone (design 4.8). The hour bar's screen-reader work of the S6 review queue
// lives in map/MapScreen.kt and rides S11, not this rung.

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.*
import com.biplov.skymere.map.TileCache
import com.biplov.skymere.ui.App
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The line in the city menu that opens the map, and the credits the map's sources ask for. */
@RunWith(RobolectricTestRunner::class) @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(sdk = [35], qualifiers = PHONE)
class MapEntryTest : ScreenTest() {
    private fun tap(n: SemanticsNodeInteraction) { n.performTouchInput { click() }; settle() }
    private val gear get() = ui.onNode(hasClickLabel("Open the settings"))
    private fun line() = ui.onNodeWithText("Map of the weather")

    /** The app with the menu open and the map's state caught in [opened], so the line can be pressed and its
     *  answer read without the map page coming up (the page needs a tile cache, and no test opens the network).
     *  [count] cities are saved; none with 0. */
    private fun menu(count: Int = 3, opened: (Boolean) -> Unit): ComponentActivity {
        shown?.pause()?.stop()?.destroy() // one window at a time, as MapWiringTest does
        val m = model(count) // outside the composition: a new model in every recomposition never lets Compose idle
        RuntimeEnvironment.setQualifiers(PHONE); val c = Robolectric.buildActivity(ComponentActivity::class.java).setup(); shown = c; val a = c.get()
        a.setContent { CompositionLocalProvider(LocalInspectionMode provides true) { App(m, onMapOpen = opened) } }; ui.waitForIdle()
        ui.onNode(hasClickLabel("Choose a city")).performTouchInput { click() }; settle(); return a
    }

    /** The line is there for a city that is open and presses the app's map state (design section 5). */
    @Test fun theLineOpensTheMap() {
        var opened = false; menu { opened = it }; settle()
        line().assertHasClickAction(); ui.onNodeWithContentDescription("Map of the weather").assertExists()
        line().performClick(); settle(); assertTrue("the line sets the app's map state", opened)
    }

    /** The line keeps out of the way while searching or editing, as the Change scene line does, and is there
     *  again after; with no city open there is no line, the map opening on a place that is not there (design 4.6). */
    @Test fun theLineKeepsOutOfTheWay() {
        var opened = false; menu { opened = it }; settle()
        ui.onNode(hasSetTextAction()).performTextInput("Le"); settle(); ui.onAllNodesWithText("Map of the weather").assertCountEquals(0)
        ui.onNodeWithContentDescription("Clear").performClick(); settle(); line().assertExists()
        row("Delhi").performTouchInput { longClick() }; settle(); ui.onNodeWithText("Edit cities").assertExists(); ui.onAllNodesWithText("Map of the weather").assertCountEquals(0)
        ui.onNodeWithText("Done").performClick(); settle(); line().assertExists(); assertFalse(opened)
        close(); shown = null; menu(count = 0) { fail("the line was pressed with no city") }; settle(); ui.onAllNodesWithText("Map of the weather").assertCountEquals(0)
    }

    /** The activity's own screen keeps the map's state for the app, as production does. The S11 owner report had the line
 *  close the menu and do nothing on the built app: MainActivity showed the app without the map's state, so the line's
 *  answer went nowhere. Pressing the line there brings the page up over the scene, and back takes it down. */
@Test fun theActivitysScreenOpensTheMapFromTheLine() {
    val m = model(3); shown?.pause()?.stop()?.destroy(); shown = null
    RuntimeEnvironment.setQualifiers(PHONE); val c = Robolectric.buildActivity(ComponentActivity::class.java).setup(); shown = c; val a = c.get()
    a.setContent { CompositionLocalProvider(LocalInspectionMode provides true) { MainScreen(m, mapCache = TileCache(Files.createTempDirectory("mapentry").toFile(), { throw IOException("no network in tests") }), mapFetchIndex = { null }) } }; ui.waitForIdle()
    ui.onNode(hasClickLabel("Choose a city")).performTouchInput { click() }; settle()
    line().performClick(); settle()
    ui.onNodeWithContentDescription("Temperature layer, tap to show").assertIsDisplayed()
    a.onBackPressedDispatcher.onBackPressed(); settle()
    ui.onAllNodesWithContentDescription("Temperature layer, tap to show").assertCountEquals(0)
}

/** The credits page says what the map sends out and who the map's sources are: OpenStreetMap's tiles under
     *  the Open Database License, and the radar of the past two hours on RainViewer's personal terms (design 4.8). */
    @Test fun theCreditsNameTheMapAndWhatItSends() {
        val a = app(model(1), open = false); settle(); tap(gear)
        ui.onNodeWithText("Licenses and privacy", substring = true).performScrollTo(); tap(ui.onNodeWithText("Licenses and privacy", substring = true)); settle()
        ui.onNodeWithText("The map").assertExists()
        ui.onNodeWithText("When you open the map, OpenStreetMap's tile server receives which parts of the map you look at, as tile numbers.", substring = true).assertExists()
        ui.onNodeWithText("With the radar layer on, RainViewer's tile server receives the same tile numbers. Tiles stay in the app's cache.", substring = true).assertExists()
        ui.onNodeWithText("Map tiles and map data, © OpenStreetMap contributors, under the Open Database License").performScrollTo().assertExists()
        ui.onNodeWithText("Radar images of the past two hours, personal and educational use").assertExists()
        ui.onNodeWithText("OpenStreetMap").assertExists(); ui.onNodeWithText("RainViewer").assertExists()
        a.onBackPressedDispatcher.onBackPressed(); settle() // back leaves the credits page for the settings
        ui.onAllNodesWithText("OpenStreetMap").assertCountEquals(0)
    }
}