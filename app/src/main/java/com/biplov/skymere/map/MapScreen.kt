package com.biplov.skymere.map

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.biplov.skymere.data.Grid
import com.biplov.skymere.data.GridPoint
import com.biplov.skymere.data.Pacing
import com.biplov.skymere.data.Place
import com.biplov.skymere.data.Radar
import com.biplov.skymere.data.RadarIndex
import com.biplov.skymere.data.Trouble
import com.biplov.skymere.ui.LocalGrey
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle as MonthName
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONException
import java.io.File

/** The greys of the settings' black and white mode (design 4.5), the same coefficients as the saturation-zero matrix of the scene's; a Canvas has no colour-filter hook, so the layers are greyed in their own colours. */
private fun greyOf(color: Int): Int {
    val l = (0.299 * ((color shr 16) and 255) + 0.587 * ((color shr 8) and 255) + 0.114 * (color and 255)).roundToInt()
    return (color and 0xFF000000.toInt()) or (l shl 16) or (l shl 8) or l
}

/**
 * The scene's chosen day: its date on the place's own clock (design 4.6, "the same place, day and hour"). The map
 * shows this day's weather and offers no other hour to the bar.
 */
class ChosenDay(val date: LocalDate, val zone: ZoneId)

/**
 * The chosen day's hours of a grid: their unix times in seconds, in the grid's order, and the clock they are read
 * on. A grid kept from another day has none here, so the page draws nothing of it and the bar stays away until the
 * answer for this day arrives (design 4.7: never a value of its own).
 */
class DayHours(val date: LocalDate, val times: List<Long>, private val zone: ZoneId) {
    /** The clock hour of the hour at [at], 0 to 23. On a day when the clocks go back the second 1 am reads as the first one. */
    fun hourOf(at: Int): Int = clock(times[at.coerceIn(0, times.lastIndex)])
    /** The position of clock hour [hour] among the hours: the hour itself, the next one where the clock skipped it, or the last one of the day for the midnight that ends it. */
    fun indexAt(hour: Int): Int = times.indexOfFirst { clock(it) >= hour }.takeIf { it >= 0 } ?: times.lastIndex
    private fun clock(t: Long) = Instant.ofEpochMilli(t * 1000).atZone(zone).hour
}

/** The hours of [day] in the grid: those that fall on its date on [ChosenDay]'s clock, out of the seven days the service sends (design 4.2). */
fun Grid.hoursOf(day: ChosenDay): DayHours = DayHours(day.date, times.filter { Instant.ofEpochMilli(it * 1000).atZone(day.zone).toLocalDate() == day.date }, day.zone)

/**
 * The map page (design 4.6 and section 5): the tiles of [MapCanvas], the row of layer choices, the weather layers
 * drawn over the tiles, the radar layer of design 4.9, the resolution line of watchpoint 8, and the hour bar. The
 * state comes in as parameters — the grids, [day], [selectedHour], [layer], [radar] — and every choice goes out as a
 * callback, so the page is stateless and [MapPage] below keeps the page's state over the app's. The layers are
 * anchored the way [MapCanvas] anchors its tiles, on the north-west corner of [view]; when a later segment draws
 * the tiles from the camera, the layers must follow it.
 *
 * A missing grid, a missing hour or a value the service left out draws nothing, never a default colour (design 4.7).
 * [day] is the scene's chosen day as it lies in the grid ([Grid.hoursOf]) and [selectedHour] a position among its
 * hours: the layers read the grid at that hour and the bar offers those hours and no other (design 4.6, "the same
 * place, day and hour").
 * [onCamera] carries the camera of [MapCanvas] out, so the host that wires the page can ask for a new grid when
 * the camera comes to rest. The credits the licences ask for ride here and are never hidden: [onCredit] for the
 * tiles' (design 4.8), [onRadarCredit] for the radar's while it is on, and [onWeatherCredit] for the weather data's.
 */
@Composable
fun MapScreen(
    view: Bounds,
    zoom: Int,
    cache: TileCache,
    grid: Grid?,
    airGrid: Grid?,
    day: DayHours?,
    selectedHour: Int,
    layer: Layer?,
    onLayer: (Layer?) -> Unit,
    onHourSelected: (Int) -> Unit,
    onCredit: () -> Unit,
    modifier: Modifier = Modifier,
    radar: Boolean = false,
    onRadar: (Boolean) -> Unit = {},
    index: RadarIndex? = null,
    radarTiles: RadarTiles? = null,
    onRadarCredit: () -> Unit = {},
    onWeatherCredit: () -> Unit = {},
    onCamera: (Camera) -> Unit = {},
) {
    val grey = LocalGrey.current
    val paper = if (grey) Color(0xFFF0F0F0) else Color(0xFFF3F0E8)
    val ink = if (grey) Color(0xFF2B2B2B) else Color(0xFF23303A)
    val blue = if (grey) Color(0xFF505050) else Color(0xFF14607F)
    Column(modifier.fillMaxSize().background(paper)) {
        // The row of choices: one layer at a time, besides None (design section 5). Every chip is described, as watchpoint 11 asks.
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (l in Layer.entries) Chip(l.label, "${l.label} layer${if (layer == l) ", shown" else ", tap to show"}", layer == l, ink, blue, paper, { onLayer(l) })
            // Radar rides in the row behind the flag (design 2.2, decision 9.4): a public or paid build never sees
            // it. One is on at a time besides None — [MapPage] keeps the weather layer and the radar in step.
            if (Radar.enabled) Chip("Radar", "Radar layer${if (radar) ", shown" else ", tap to show"}", radar, ink, blue, paper, { onRadar(true) })
            // None is not on offer while the radar is up (S8 review note 5): the radar's own chip puts it down, and None would read as shown when it is not.
            if (!radar) Chip("None", "No layer${if (layer == null) ", shown" else ", tap to show"}", layer == null, ink, blue, paper, { onLayer(null) })
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            MapCanvas(view, zoom, cache, onCredit = onCredit, modifier = Modifier.fillMaxSize(), onCamera = onCamera)
            val z = zoom.coerceIn(0, TileSource.MAX_ZOOM)
            val first = Geo.tileOf(view.north, view.west, z)
            // The place of a grid point in pixels, the way MapCanvas lays its tiles: the view's north-west corner at the canvas corner, columns wrapping at the antimeridian.
            fun pixel(p: GridPoint): Pixel {
                val t = Geo.project(p.lat, p.lon, z)
                var east = t.x - first.x; if (east < 0) east += Geo.tilesPerSide(z) // columns wrap at the antimeridian, as the tiles are drawn
                return Pixel((east * TileLoader.TILE_PX).toFloat(), ((t.y - first.y) * TileLoader.TILE_PX).toFloat())
            }
            val source = when (layer) { Layer.AIR -> airGrid; Layer.TEMPERATURE, Layer.RAIN, Layer.WIND, null -> grid }
            val time = day?.times?.getOrNull(selectedHour)
            val cell = source?.let { Layers.cellSide(it) { pixel(it) } }
            Canvas(Modifier.fillMaxSize()) {
                fun shade(c: Int) = if (grey) greyOf(c) else c
                when {
                    // No grid, no hour of the chosen day for it, or no mapping: nothing is drawn, never a value of its own (design 4.7).
                    source == null || time == null || cell == null -> Unit
                    layer == Layer.WIND -> drawWind(Layers.arrows(source, time, { pixel(it) }, cell).map { it.copy(color = shade(it.color)) })
                    layer != null -> drawFills(Layers.fills(source, time, layer, { pixel(it) }, cell).map { it.copy(color = shade(it.color)) })
                }
            }
            // The radar layer rides over the tiles when the Radar chip is on and the flag carries it (design 4.9);
            // RadarLayer stands down on its own when the flag is off, so a public or paid build composes nothing
            // radar-shaped whatever is handed in here.
            if (radar && Radar.enabled && radarTiles != null) RadarLayer(view, zoom, index, radarTiles, onRadarCredit, Modifier.fillMaxSize())
            // Watchpoint 8: one line under the title when the view is closer in than the models are.
            Layers.resolutionNote(view)?.let { BasicText(it, Modifier.align(Alignment.TopStart).padding(6.dp).background(paper), TextStyle(ink, 11.sp)) }
            // The credit the weather licence asks for, beside the data and never hidden (design 4.8).
            BasicText(
                "Weather data by Open-Meteo.com",
                Modifier.align(Alignment.BottomStart).padding(start = 8.dp, bottom = 4.dp).clickable { onWeatherCredit() }.semantics { contentDescription = "Weather data by Open-Meteo.com, tap to open open-meteo.com" },
                TextStyle(ink, 11.sp),
            )
        }
        // The hour bar (design section 5), shown when the chosen day has hours to choose.
        day?.let { d -> d.times.takeIf { it.isNotEmpty() }?.let { HourBar(it, d.date, selectedHour.coerceIn(0, it.lastIndex), ink, onHourSelected) } }
    }
}

/** One choice of the layer row: described for the screen reader, as watchpoint 11 asks, and the one on stands out in the app's blue. */
@Composable
private fun Chip(label: String, desc: String, on: Boolean, ink: Color, blue: Color, paper: Color, onPress: () -> Unit) {
    BasicText(label,
        Modifier.clip(RoundedCornerShape(50)).background(if (on) blue else paper).clickable { onPress() }.semantics { contentDescription = desc; role = Role.Button },
        TextStyle(if (on) Color.White else ink, 13.sp).copy(fontWeight = FontWeight.Medium),
    )
}

/**
 * The hour bar along the bottom: a drag or a tap picks the hour, as it does on the scene (design section 5).
 * It is described for the screen reader with the day it stands on and the hour it stands on, as watchpoint 11 and
 * the house rule ask.
 */
@Composable
private fun HourBar(hours: List<Long>, date: LocalDate, selected: Int, ink: Color, onSelected: (Int) -> Unit, modifier: Modifier = Modifier) {
    fun pick(x: Float, width: Float) { if (width > 0f) onSelected((x / width * hours.size).toInt().coerceIn(0, hours.lastIndex)) }
    val day = "${date.dayOfMonth} ${date.month.getDisplayName(MonthName.FULL, Locale.ENGLISH)}"
    Box(Modifier.fillMaxWidth().height(36.dp).then(modifier)
        .pointerInput(hours.size) { detectHorizontalDragGestures { change, _ -> pick(change.position.x, size.width.toFloat()) } }
        .pointerInput(hours.size) { detectTapGestures { pick(it.x, size.width.toFloat()) } }
        .semantics { contentDescription = "Hour of the day, $day, hour ${selected + 1} of ${hours.size}. Drag or tap to choose the hour." }) {
        Canvas(Modifier.fillMaxSize()) {
            val y = size.height / 2f
            drawLine(ink.copy(alpha = .3f), Offset(8f, y), Offset(size.width - 8f, y), 2f, StrokeCap.Round)
            drawCircle(ink, 6f, Offset(8f + (size.width - 16f) * ((selected + .5) / hours.size).toFloat(), y))
        }
    }
}

/**
 * The zoom the map opens at (design 4.6, "[I] about 60 km across"): 1080 pixels are about 41 km across at the equator
 * at zoom 12, the nearest whole zoom to that intent, and about twice it at zoom 11. The tile count of the opening
 * view does not depend on the zoom — [viewAt] sizes the view in pixels and every zoom draws its tiles at the same
 * 256 pixels — so a 1080 by 2400 pixel view covers some 50 to 55 tiles at zoom 11, 12 and 13 alike, and the loader
 * asks for its cap of 40 ([TileLoader.MAX_TILES]), leaving the foot of such a page a placeholder. That shortfall is the
 * S3 cap against the size of the page, which is counted whole with the chip row and the hour bar, and it waits for
 * the segment that draws the tiles from the camera and keeps views within reason; it is no reason to prefer one
 * zoom over another.
 */
const val OPEN_ZOOM = 12

/** The view the map opens on (design 4.6): [place] at the middle, the ground [widthPx] by [heightPx] pixels across and down at [zoom], as [viewAt] lays it out about a place. */
fun viewAt(place: Place, zoom: Int, widthPx: Float, heightPx: Float): Bounds = viewAt(LatLon(place.lat, place.lon), zoom, widthPx, heightPx)

/**
 * The view with [centre] at the middle, the ground [widthPx] by [heightPx] pixels across and down at [zoom]. A
 * 256-pixel tile is one tile unit at every zoom, so a pixel is worth 1/256 of a tile unit whatever the zoom, and the
 * centre sits at the middle of the view to the pixel in longitude and within a hair of it in latitude, for the
 * Mercator projection is not symmetric about an arbitrary latitude. A view across the antimeridian comes out with
 * its [Bounds.west] east of its [Bounds.east], which [Geo.tilesCovering] and [TileLoader.tilesFor] both take in
 * their stride.
 */
fun viewAt(centre: LatLon, zoom: Int, widthPx: Float, heightPx: Float): Bounds {
    val z = zoom.coerceIn(0, TileSource.MAX_ZOOM)
    val c = Geo.project(centre.lat, centre.lon, z)
    val half = (widthPx.toDouble() / (2 * TileLoader.TILE_PX))
    val drop = (heightPx.toDouble() / (2 * TileLoader.TILE_PX))
    val nw = Geo.unproject(c.x - half, c.y - drop, z)
    val se = Geo.unproject(c.x + half, c.y + drop, z)
    return Bounds(nw.lat, se.lat, nw.lon, se.lon)
}

/**
 * The index a refresh stands on (S7 review note 1): the fresh one only when its frames actually changed, so a
 * refresh whose frames are the same keeps the old index — the same instance — and neither the playback loop nor
 * the scrubber resets under the user's hand. The first index stands as it is; a null answer keeps what was there.
 * A new host counts as a change (S8 review note 4): the same frames served from elsewhere are asked for there, not
 * from the host that no longer serves them.
 */
fun keptRadarIndex(old: RadarIndex?, fresh: RadarIndex?): RadarIndex? = when {
    fresh == null -> old
    old == null -> fresh
    old.host == fresh.host && old.frames == fresh.frames && old.past == fresh.past && old.nowcast == fresh.nowcast -> old
    else -> fresh
}

/**
 * What the next ask for the index is paced on, in milliseconds (design 4.9: when its generated time is ten minutes
 * old): the generated time, or, for an index that came without one, the time it was fetched (S8 review note 3) —
 * so an answer that names no generated time is still not asked for again every minute the map is open.
 */
fun radarPacedOn(index: RadarIndex): Long = if (index.generated > 0) index.generated * 1000 else index.fetchedAt

/** The patience before the camera is taken to have come to rest, after its last move. */
private const val CAMERA_IDLE_MS = 500L
/** How often the page repeats its view to the app while it is open; the app's pacing rule decides whether anything is asked for. */
private const val GRID_LOOK_MS = 60_000L

/**
 * The radar index of the page (design 4.9), refreshed on the app's own [Pacing] rule with the radar's ten-minute
 * freshness ([Radar.FRESH]): the index kept on disk, through [kept], opens the layer at once — offline too — and
 * paces the first ask as a fresh one is paced; then the index is asked for again once what it stands on is ten
 * minutes old, backing off after a failure as the rest of the app does. Every fresh answer is handed to [keep]
 * with its fetch time for the next opening. The index is only swapped when its frames actually changed
 * ([keptRadarIndex]), so a refresh cannot reset the playback loop or jump the scrubber. Null when the flag is off —
 * then no request is ever made and nothing is read (design 2.2) — and while there is no index.
 */
@Composable
fun rememberRadarIndex(fetchIndex: () -> String?, now: () -> Long = System::currentTimeMillis, kept: () -> RadarIndex? = { null }, keep: (String, Long) -> Unit = { _, _ -> }): RadarIndex? {
    if (!Radar.enabled) return null
    var index by remember { mutableStateOf<RadarIndex?>(null) }
    LaunchedEffect(fetchIndex, now, kept, keep) {
        val pacing = Pacing()
        val saved = try { withContext(Dispatchers.IO) { kept() } } catch (e: Exception) { null } // the store counts a damaged file as missing; nothing else may stop the layer
        index = keptRadarIndex(null, saved)
        var stoodOn = saved?.let(::radarPacedOn) // what the ask is paced on, in milliseconds; null while there is no index
        while (true) {
            val t = now()
            if (pacing.due(stoodOn, t, Radar.FRESH)) {
                val text = try { withContext(Dispatchers.IO) { fetchIndex() } } catch (e: Exception) { null }
                val fresh = try { text?.let { Radar.parse(it, t) } } catch (e: JSONException) { null }
                if (fresh == null) pacing.failed(now())
                else {
                    pacing.worked()
                    index = keptRadarIndex(index, fresh)
                    stoodOn = radarPacedOn(fresh)
                    try { withContext(Dispatchers.IO) { keep(text!!, fresh.fetchedAt) } } catch (e: Exception) { null } // kept for the next opening only; a disk that cannot take it loses nothing now
                }
            }
            delay(60_000) // looked over once a minute; the pacing rule decides when the ask goes out
        }
    }
    return index
}

/**
 * The age of the grid, as the line of the bottom (design section 5): null while the grid is fresh enough to say
 * nothing — under the half hour the grid's own refresh waits ([Pacing.FRESH]) — and then "Updated 3 h ago" or, under
 * an hour, "Updated 45 min ago".
 */
fun updatedText(fetchedAt: Long, now: Long): String? {
    val mins = (now - fetchedAt) / 60_000L
    if (mins < 30) return null
    return if (mins < 60) "Updated $mins min ago" else "Updated ${mins / 60} h ago"
}

/** The patience of the hour bar before it walks back to the present hour, the scene's own (ui/SceneScreen.kt RETURN_MS). */
private const val HOUR_RETURN_MS = 3000L

/**
 * The map as a page over the scene (design 4.6 and section 5, row S8): the scene's place, day and hour open it, the
 * layer row, the hour bar and the radar chip keep their state here, and every choice is the page's own — the app's
 * state stays outside, and this is what [com.biplov.skymere.ui.App] composes over the covered scene.
 *
 * [hour] is the scene's hour at the opening; the hour bar then moves with the user's hand and, after a while,
 * walks back to [currentHour] — the scene's present hour, which moves on as the hours pass (design section 5: the
 * drag "returns to the present hour after a while", as it does on the scene). [place] keys the page's state, so
 * opening another city starts fresh, and [day] is the scene's chosen day (design 4.6, "the same place, day and
 * hour"): the layers read the grids at that day's hours and the bar offers those and no other, so another day
 * chosen in the scene re-indexes the page without another request.
 *
 * The grids come in as parameters: the page draws what it is given and nothing of its own (design 4.7), and a
 * call that failed with nothing on hand is said in [trouble]'s own words. The page hands the view it shows to
 * [onView] — at its opening, every minute it stays open and when the camera comes to rest somewhere else — and the
 * app asks for the grid of that view on its own pacing rule (design 4.3). The tile cache and the radar tiles live
 * in the app's own cache directories, one per source; [fetchIndex] is the radar index answer, [Radar.fetch] in
 * production, and [keptIndex] and [keepIndex] the app's copy of it for the next opening (design 4.9) — all
 * injectable, so tests never open the network.
 */
@Composable
fun MapPage(
    place: Place,
    hour: Int,
    onCredit: () -> Unit,
    onRadarCredit: () -> Unit = {},
    onWeatherCredit: () -> Unit = {},
    modifier: Modifier = Modifier,
    grid: Grid? = null,
    airGrid: Grid? = null,
    day: ChosenDay? = null,
    trouble: Trouble? = null,
    cache: TileCache? = null,
    radarTiles: RadarTiles? = null,
    fetchIndex: (() -> String?)? = null,
    keptIndex: (() -> RadarIndex?)? = null,
    keepIndex: ((String, Long) -> Unit)? = null,
    now: () -> Long = System::currentTimeMillis,
    currentHour: () -> Int = { hour },
    onView: (Bounds, Int) -> Unit = { _, _ -> },
) {
    val context = LocalContext.current
    // The tiles and the radar index live in the app's own cache directories, one per source (design 2.3, 4.9).
    val tiles = cache ?: remember { TileCache(File(context.cacheDir, "tiles")) }
    val radar = radarTiles ?: remember { RadarTiles(File(context.cacheDir, "radar")) }
    val index = rememberRadarIndex(fetchIndex ?: { Radar.fetch() }, now, keptIndex ?: { null }, keepIndex ?: { _, _ -> })
    val grey = LocalGrey.current
    val ink = if (grey) Color(0xFF2B2B2B) else Color(0xFF23303A)
    var layer by remember(place.id) { mutableStateOf<Layer?>(null) }
    var radarOn by remember(place.id) { mutableStateOf(false) }
    var hourOn by remember(place.id) { mutableIntStateOf(hour) }
    var zoom by remember(place.id) { mutableIntStateOf(OPEN_ZOOM) }
    // The scene's chosen day picks its hours out of the grids (design 4.6): the bar offers them and each layer reads
    // its grid at the one chosen. The hours are the weather grid's, or the air grid's when the weather call failed.
    val hours = remember(grid, airGrid, day) { (grid ?: airGrid)?.let { g -> day?.let { g.hoursOf(it) } }?.takeIf { it.times.isNotEmpty() } }
    // Looking around the hours is a visit, as on the scene: after a while the bar walks back to the present hour,
    // and a drag within the while restarts the wait (design section 5, ui/SceneScreen.kt).
    val patience = LocalAccessibilityManager.current?.calculateRecommendedTimeoutMillis(HOUR_RETURN_MS, containsText = true, containsControls = true) ?: HOUR_RETURN_MS
    LaunchedEffect(hourOn) {
        val present = currentHour()
        if (hourOn != present) { delay(patience); hourOn = currentHour() }
    }
    // The page keeps clear of the system bars (owner's run of the 1.3.0 build: the layer row sat under the status bar
    // and the hour bar under the navigation bar), as the settings page does; the scene behind shows in the strips.
    BoxWithConstraints(modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        // The view opens on the place at the city zoom (design 4.6). It is counted over the page's own size: the
        // chip row and the hour bar above and below the map area make the view a little taller than the map area,
        // so the place sits a little below the middle of the map area until a later segment draws from the camera,
        // which knows the true canvas size.
        val density = LocalDensity.current
        val width = with(density) { maxWidth.toPx() }; val height = with(density) { maxHeight.toPx() }
        val view = viewAt(place, zoom, width, height)
        // The view goes out at the opening and every minute while the page is open; the app's pacing rule decides
        // whether a grid is asked for (design 4.3). The camera's own view goes out once the camera has come to rest
        // after a move, as the view about its centre at its zoom, the same size on the screen.
        val report by rememberUpdatedState(onView)
        LaunchedEffect(view, zoom) { while (true) { report(view, zoom); delay(GRID_LOOK_MS) } }
        var camera by remember(view, zoom) { mutableStateOf<Camera?>(null) }
        LaunchedEffect(camera) {
            val c = camera ?: return@LaunchedEffect
            delay(CAMERA_IDLE_MS)
            val z = c.zoom.roundToInt().coerceIn(0, TileSource.MAX_ZOOM)
            report(viewAt(LatLon(c.centerLat, c.centerLon), z, width, height), z)
        }
        MapScreen(
            view, zoom, tiles, grid, airGrid, hours, hours?.indexAt(hourOn) ?: 0, layer,
            { layer = it; radarOn = false }, // one at a time besides None: a weather layer, and None too, puts the radar down
            { at -> hours?.let { hourOn = it.hourOf(at) } },
            onCredit,
            radar = radarOn,
            onRadar = { radarOn = it; if (it) layer = null },
            index = index,
            radarTiles = radar,
            onRadarCredit = onRadarCredit,
            onWeatherCredit = onWeatherCredit,
            onCamera = { camera = it },
        )
        // No weather and a call that failed: one line says so, in the trouble's own words (design 4.3, 4.7). A grid
        // on hand is shown with its age instead, below. The top end is the weather's own place, where nothing else sits.
        if (grid == null && trouble != null) BasicText(trouble.says, Modifier.align(Alignment.TopEnd).padding(6.dp), TextStyle(ink, 10.sp))
        // The age of an old grid (design section 5). The bottom strip is the attribution's own (design 4.8: never
        // hidden), so this rides at the top end, where nothing else sits.
        grid?.let { g -> updatedText(g.fetchedAt, now())?.let { BasicText(it, Modifier.align(Alignment.TopEnd).padding(6.dp), TextStyle(ink, 10.sp)) } }
    }
}
