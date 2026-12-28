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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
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
import com.biplov.skymere.ui.LocalGrey
import kotlin.math.roundToInt

/** The greys of the settings' black and white mode (design 4.5), the same coefficients as the saturation-zero matrix of the scene's; a Canvas has no colour-filter hook, so the layers are greyed in their own colours. */
private fun greyOf(color: Int): Int {
    val l = (0.299 * ((color shr 16) and 255) + 0.587 * ((color shr 8) and 255) + 0.114 * (color and 255)).roundToInt()
    return (color and 0xFF000000.toInt()) or (l shl 16) or (l shl 8) or l
}

/**
 * The map page (design 4.6 and section 5): the tiles of [MapCanvas], the row of layer choices, the weather layers
 * drawn over the tiles, the resolution line of watchpoint 8, and the hour bar. This is the placeholder page of S6:
 * the state comes in as parameters — the grids, [selectedHour], [layer] — and every choice goes out as a callback,
 * because the wiring to the model rides in S8. The layers are anchored the way [MapCanvas] anchors its tiles, on
 * the north-west corner of [view]; when a later segment draws the tiles from the camera, the layers must follow it.
 *
 * A missing grid, a missing hour or a value the service left out draws nothing, never a default colour (design 4.7).
 * [onCamera] carries the camera of [MapCanvas] out, so the host that wires the page can ask for a new grid when
 * the camera comes to rest.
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
            // Watchpoint 8: one line under the title when the view is closer in than the models are.
            Layers.resolutionNote(view)?.let { BasicText(it, Modifier.align(Alignment.TopStart).padding(6.dp).background(paper), TextStyle(ink, 11.sp)) }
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