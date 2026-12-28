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
import com.biplov.skymere.ui.LocalGrey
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
 * The map page (design 4.6 and section 5): the tiles of [MapCanvas], the row of layer choices, the weather layers
 * drawn over the tiles, the radar layer of design 4.9, the resolution line of watchpoint 8, and the hour bar. The
 * state comes in as parameters — the grids, [selectedHour], [layer], [radar] — and every choice goes out as a
 * callback, so the page is stateless and [MapPage] below keeps the page's state over the app's. The layers are
 * anchored the way [MapCanvas] anchors its tiles, on the north-west corner of [view]; when a later segment draws
 * the tiles from the camera, the layers must follow it.
 *
 * A missing grid, a missing hour or a value the service left out draws nothing, never a default colour (design 4.7).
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
            Chip("None", "No layer${if (layer == null) ", shown" else ", tap to show"}", layer == null, ink, blue, paper, { onLayer(null) })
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
            val hour = source?.times?.getOrNull(selectedHour)
            val cell = source?.let { Layers.cellSide(it) { pixel(it) } }
            Canvas(Modifier.fillMaxSize()) {
                fun shade(c: Int) = if (grey) greyOf(c) else c
                when {
                    // No grid, no hour for it, or no mapping: nothing is drawn, never a value of its own (design 4.7).
                    source == null || hour == null || cell == null -> Unit
                    layer == Layer.WIND -> drawWind(Layers.arrows(source, hour, { pixel(it) }, cell).map { it.copy(color = shade(it.color)) })
                    layer != null -> drawFills(Layers.fills(source, hour, layer, { pixel(it) }, cell).map { it.copy(color = shade(it.color)) })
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
        // The hour bar (design section 5), shown when there are hours to choose.
        grid?.times?.takeIf { it.isNotEmpty() }?.let { HourBar(it, selectedHour, ink, onHourSelected) }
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
 * It is described for the screen reader with the hour it stands on, as watchpoint 11 and the house rule ask.
 */
@Composable
private fun HourBar(hours: List<Long>, selected: Int, ink: Color, onSelected: (Int) -> Unit, modifier: Modifier = Modifier) {
    fun pick(x: Float, width: Float) { if (width > 0f) onSelected((x / width * hours.size).toInt().coerceIn(0, hours.lastIndex)) }
    Box(Modifier.fillMaxWidth().height(36.dp).then(modifier)
        .pointerInput(hours.size) { detectHorizontalDragGestures { change, _ -> pick(change.position.x, size.width.toFloat()) } }
        .pointerInput(hours.size) { detectTapGestures { pick(it.x, size.width.toFloat()) } }
        .semantics { contentDescription = "Hour of the day, hour ${selected + 1} of ${hours.size}. Drag or tap to choose the hour." }) {
        Canvas(Modifier.fillMaxSize()) {
            val y = size.height / 2f
            drawLine(ink.copy(alpha = .3f), Offset(8f, y), Offset(size.width - 8f, y), 2f, StrokeCap.Round)
            drawCircle(ink, 6f, Offset(8f + (size.width - 16f) * ((selected + .5) / hours.size).toFloat(), y))
        }
    }
}

/**
 * The zoom the map opens at (design 4.6, "[I] about 60 km across"): a phone screen shows about 20 km at zoom 12 and
 * about 80 km at zoom 11, and the view of zoom 11 (about 50 tiles on a phone) passes the loader's 40-tile cap and
 * would leave the foot of the map a placeholder until S4's camera keeps views within reason — so the page opens at
 * the zoom whose whole view fits the cap, and the 60 km intent waits for that segment.
 */
const val OPEN_ZOOM = 12

/**
 * The view the map opens on (design 4.6): [place] at the middle, the ground [widthPx] by [heightPx] pixels across
 * and down at [zoom]. A 256-pixel tile is one tile unit at every zoom, so a pixel is worth 1/256 of a tile unit
 * whatever the zoom, and the place sits at the middle of the view to the pixel in longitude and within a hair of
 * it in latitude, for the Mercator projection is not symmetric about an arbitrary latitude. A view across the
 * antimeridian comes out with its [Bounds.west] east of its [Bounds.east], which [Geo.tilesCovering] and
 * [TileLoader.tilesFor] both take in their stride.
 */
fun viewAt(place: Place, zoom: Int, widthPx: Float, heightPx: Float): Bounds {
    val z = zoom.coerceIn(0, TileSource.MAX_ZOOM)
    val centre = Geo.project(place.lat, place.lon, z)
    val half = (widthPx.toDouble() / (2 * TileLoader.TILE_PX))
    val drop = (heightPx.toDouble() / (2 * TileLoader.TILE_PX))
    val nw = Geo.unproject(centre.x - half, centre.y - drop, z)
    val se = Geo.unproject(centre.x + half, centre.y + drop, z)
    return Bounds(nw.lat, se.lat, nw.lon, se.lon)
}

/**
 * The index a refresh stands on (S7 review note 1): the fresh one only when its frames actually changed, so a
 * refresh whose frames are the same keeps the old index — the same instance — and neither the playback loop nor
 * the scrubber resets under the user's hand. The first index stands as it is; a null answer keeps what was there.
 */
fun keptRadarIndex(old: RadarIndex?, fresh: RadarIndex?): RadarIndex? = when {
    fresh == null -> old
    old == null -> fresh
    old.frames == fresh.frames && old.past == fresh.past && old.nowcast == fresh.nowcast -> old
    else -> fresh
}

/**
 * The radar index of the page (design 4.9), refreshed on the app's own [Pacing] rule with the radar's ten-minute
 * freshness ([Radar.FRESH]): asked for at once so the layer opens at the start, then again once its generated time
 * is ten minutes old, backing off after a failure as the rest of the app does. The index is only swapped when its
 * frames actually changed ([keptRadarIndex]), so a refresh cannot reset the playback loop or jump the scrubber.
 * Null when the flag is off — then no request is ever made (design 2.2) — and while there is no index.
 */
@Composable
fun rememberRadarIndex(fetchIndex: () -> String?, now: () -> Long = System::currentTimeMillis): RadarIndex? {
    if (!Radar.enabled) return null
    var index by remember { mutableStateOf<RadarIndex?>(null) }
    LaunchedEffect(fetchIndex, now) {
        val pacing = Pacing()
        var generatedAt: Long? = null // the generated time of the index on hand, in milliseconds; null while there is none
        while (true) {
            val t = now()
            if (pacing.due(generatedAt, t, Radar.FRESH)) {
                val text = try { withContext(Dispatchers.IO) { fetchIndex() } } catch (e: Exception) { null }
                val fresh = text?.let { try { Radar.parse(it, t) } catch (e: JSONException) { null } }
                if (fresh == null) pacing.failed(now())
                else {
                    pacing.worked()
                    index = keptRadarIndex(index, fresh)
                    generatedAt = fresh.generated * 1000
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
 * The map as a page over the scene (design 4.6 and section 5, row S8): the scene's place and hour open it, the
 * layer row, the hour bar and the radar chip keep their state here, and every choice is the page's own — the app's
 * state stays outside, and this is what [com.biplov.skymere.ui.App] composes over the covered scene.
 *
 * [hour] is the scene's hour at the opening; the hour bar then moves with the user's hand and, after a while,
 * walks back to [currentHour] — the scene's present hour, which moves on as the hours pass (design section 5: the
 * drag "returns to the present hour after a while", as it does on the scene). [place] and [hour] key the page's
 * state, so opening another city or reopening the map starts fresh.
 *
 * The grids come in as parameters: the page draws what it is given and nothing of its own (design 4.7). The tile
 * cache and the radar tiles live in the app's own cache directories, one per source, and [fetchIndex] is the radar
 * index answer, [Radar.fetch] in production — all injectable, so tests never open the network.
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
    cache: TileCache? = null,
    radarTiles: RadarTiles? = null,
    fetchIndex: (() -> String?)? = null,
    now: () -> Long = System::currentTimeMillis,
    currentHour: () -> Int = { hour },
) {
    val context = LocalContext.current
    // The tiles and the radar index live in the app's own cache directories, one per source (design 2.3, 4.9).
    val tiles = cache ?: remember { TileCache(File(context.cacheDir, "tiles")) }
    val radar = radarTiles ?: remember { RadarTiles(File(context.cacheDir, "radar")) }
    val index = rememberRadarIndex(fetchIndex ?: { Radar.fetch() }, now)
    val grey = LocalGrey.current
    val ink = if (grey) Color(0xFF2B2B2B) else Color(0xFF23303A)
    var layer by remember(place.id) { mutableStateOf<Layer?>(null) }
    var radarOn by remember(place.id) { mutableStateOf(false) }
    var hourOn by remember(place.id) { mutableIntStateOf(hour) }
    var zoom by remember(place.id) { mutableIntStateOf(OPEN_ZOOM) }
    // Looking around the hours is a visit, as on the scene: after a while the bar walks back to the present hour,
    // and a drag within the while restarts the wait (design section 5, ui/SceneScreen.kt).
    val patience = LocalAccessibilityManager.current?.calculateRecommendedTimeoutMillis(HOUR_RETURN_MS, containsText = true, containsControls = true) ?: HOUR_RETURN_MS
    LaunchedEffect(hourOn) {
        val present = currentHour()
        if (hourOn != present) { delay(patience); hourOn = currentHour() }
    }
    BoxWithConstraints(modifier.fillMaxSize()) {
        // The view opens on the place at the city zoom (design 4.6). It is counted over the page's own size: the
        // chip row and the hour bar above and below the map area make the view a little taller than the map area,
        // so the place sits a little below the middle of the map area until a later segment draws from the camera,
        // which knows the true canvas size.
        val view = with(LocalDensity.current) { viewAt(place, zoom, maxWidth.toPx(), maxHeight.toPx()) }
        MapScreen(
            view, zoom, tiles, grid, airGrid, hourOn, layer,
            { layer = it; radarOn = false }, // one at a time besides None: a weather layer, and None too, puts the radar down
            { hourOn = it },
            onCredit,
            radar = radarOn,
            onRadar = { radarOn = it; if (it) layer = null },
            index = index,
            radarTiles = radar,
            onRadarCredit = onRadarCredit,
            onWeatherCredit = onWeatherCredit,
        )
        // The age of an old grid (design section 5). The bottom strip is the attribution's own (design 4.8: never
        // hidden), so this rides at the top end, where nothing else sits.
        grid?.let { g -> updatedText(g.fetchedAt, now())?.let { BasicText(it, Modifier.align(Alignment.TopEnd).padding(6.dp), TextStyle(ink, 10.sp)) } }
    }
}