package com.biplov.skymere.map

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import com.biplov.skymere.data.Air
import com.biplov.skymere.data.Grid
import com.biplov.skymere.data.GridPoint
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.roundToInt
import kotlin.math.sin

/** A layer the map draws over the tiles (design section 5). One is on at a time, as the row of choices asks. */
enum class Layer(val label: String) { TEMPERATURE("Temperature"), RAIN("Rain"), WIND("Wind"), AIR("Air quality") }

/** A place in pixels of the canvas. Pure, so the painters below are tested on the Java virtual machine. */
data class Pixel(val x: Float, val y: Float)

/** One square of a fill layer: the centre of the cell in pixels, its side in pixels, and its colour as 0xAARRGGBB. */
data class FillMark(val x: Float, val y: Float, val side: Float, val color: Int)

/** One wind arrow: its centre in pixels, the way the wind goes in degrees clockwise from north, its length in pixels, and its colour. */
data class ArrowMark(val x: Float, val y: Float, val bearing: Double, val length: Float, val color: Int)

/**
 * The drawing of the weather layers (design 4.5 and section 5): the painters take a [Grid] and the hour asked for,
 * over places the caller maps to pixels, and hand back plain marks. There are no Android types in the marks, so the
 * colour of a known value is tested on the Java virtual machine; the [DrawScope] extensions at the bottom are the
 * thin drawing.
 *
 * The house rule holds throughout: a value the service left out draws nothing — never a zero and never a default
 * colour — and no rain leaves the map clear.
 */
object Layers {
    /** The temperature ramp in the app's own colours (design 4.6, so the map and the scene agree): the night's blue, the cool and warm of the splash, and the sunset coral of the clear day. */
    private val RAMP = listOf(-20.0 to 0xFF17375A, -5.0 to 0xFF5B8FA8, 10.0 to 0xFF86CFC2, 22.0 to 0xFFFFC86B, 35.0 to 0xFFE07A66)

    /** The colour of [celsius] on the ramp, mixed between its stops; the end stops stand for everything past them. */
    fun tempColor(celsius: Double): Int {
        if (celsius <= RAMP.first().first) return RAMP.first().second.toInt()
        if (celsius >= RAMP.last().first) return RAMP.last().second.toInt()
        var i = 0; while (i < RAMP.size - 2 && celsius > RAMP[i + 1].first) i++
        val (lo, a) = RAMP[i]; val (hi, b) = RAMP[i + 1]
        val t = (celsius - lo) / (hi - lo)
        fun ch(shift: Int) = round((a shr shift and 255) + ((b shr shift and 255) - (a shr shift and 255)) * t).toInt()
        return 0xFF000000.toInt() or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** Blue by the millimetres an hour, the app's own blue and lighter for less (design section 5); null for no rain, which leaves the map clear. */
    fun rainColor(mm: Double): Int? = if (mm <= 0.0) null else (((76 + 166 * min(1.0, mm / 10.0)).roundToInt()).toLong() shl 24 or 0x0014607FL).toInt()

    /** The six colours of the United States index, in the order and the thresholds of [Air.band], which names the band they belong to. */
    fun aqiColor(aqi: Int): Int = when { aqi <= 50 -> 0xFF00E400; aqi <= 100 -> 0xFFFFFF00; aqi <= 150 -> 0xFFFF7E00; aqi <= 200 -> 0xFFFF0000; aqi <= 300 -> 0xFF99004C; else -> 0xFF7E0023 }.toInt()

    /** The ink of a wind arrow, the app's own dark ink over the tiles. */
    private val ARROW = 0xFF23303A.toInt()

    /**
     * The fill cells of [layer] — temperature, rain or air — at the unix time [hour] in seconds, read through
     * [GridPoint.at] so a place on another clock still answers within half an hour. [at] maps a place to its pixel
     * and may answer null for one the caller does not draw; [cell] is the side of a square in pixels. A place whose
     * hour the service left out is skipped, and so is a place with no value for the layer.
     */
    fun fills(grid: Grid, hour: Long, layer: Layer, at: (GridPoint) -> Pixel?, cell: Float): List<FillMark> {
        require(layer != Layer.WIND) { "wind is drawn as arrows, not fills" }
        val marks = ArrayList<FillMark>(grid.points.size)
        for (p in grid.points) {
            val px = at(p) ?: continue
            val color = when (layer) {
                Layer.TEMPERATURE -> p.at(hour)?.temp?.let(::tempColor)
                Layer.RAIN -> p.at(hour)?.rain?.let(::rainColor)
                Layer.AIR -> p.at(hour)?.aqi?.let(::aqiColor)
                Layer.WIND -> null
            } ?: continue
            marks += FillMark(px.x, px.y, cell, color)
        }
        return marks
    }

    /**
     * One arrow per place with both the speed and the direction, pointing where the wind goes: the service gives
     * where the wind comes from, so the arrow is turned half a turn from it (design section 5). Its length runs with
     * the speed, from a third of the cell at a breath to the whole cell at 50 km/h and beyond. A place missing the
     * speed or the direction draws no arrow, as the house rule asks.
     */
    fun arrows(grid: Grid, hour: Long, at: (GridPoint) -> Pixel?, cell: Float): List<ArrowMark> = grid.points.mapNotNull { p ->
        val px = at(p) ?: return@mapNotNull null
        val h = p.at(hour) ?: return@mapNotNull null
        val w = h.wind ?: return@mapNotNull null; val from = h.from ?: return@mapNotNull null
        ArrowMark(px.x, px.y, from + 180.0, cell * (0.35 + 0.65 * (w / 50.0).coerceIn(0.0, 1.0)).toFloat(), ARROW)
    }

    /**
     * The side of one grid cell in pixels, so the squares of a fill layer nearly meet: the distance to a
     * neighbouring place, taken from the first few places of the grid because the service may put two on one place.
     * Null for a single point or when the caller maps no place.
     */
    fun cellSide(grid: Grid, at: (GridPoint) -> Pixel?): Float? {
        val a = at(grid.points.first()) ?: return null
        return listOf(1, 2, grid.points.size / 2, grid.points.lastIndex).asSequence()
            .filter { it in grid.points.indices && it != 0 }
            .mapNotNull { j -> at(grid.points[j])?.let { hypot((it.x - a.x).toDouble(), (it.y - a.y).toDouble()) } }
            .firstOrNull { it > 0.0 }?.toFloat()
    }

    /** Watchpoint 8: the values are model output about 11 km or coarser apart, so a view narrower than that says so in one line; null when the view is as wide as the models. */
    fun resolutionNote(view: Bounds): String? =
        if (view.lonSpan * 111.32 * cos(Math.toRadians((view.north + view.south) / 2.0)) < 11.0) "Model values, about 11 km apart" else null
}

/** Draws the fill marks as squares with hard edges, centred on their place, in the layer's own colour (design 4.5). */
fun DrawScope.drawFills(marks: List<FillMark>) {
    for (m in marks) drawRect(Color(m.color), topLeft = Offset(m.x - m.side / 2f, m.y - m.side / 2f), size = Size(m.side, m.side))
}

/** Draws the wind arrows: a shaft pointing where the wind goes and two strokes leaning back from its tip for the head. */
fun DrawScope.drawWind(marks: List<ArrowMark>) {
    for (a in marks) {
        val b = Math.toRadians(a.bearing); val dx = sin(b).toFloat(); val dy = -cos(b).toFloat()
        val tip = Offset(a.x + dx * a.length / 2f, a.y + dy * a.length / 2f)
        val pen = max(1f, a.length / 7f)
        drawLine(Color(a.color), Offset(a.x - dx * a.length / 2f, a.y - dy * a.length / 2f), tip, pen, StrokeCap.Round)
        for (side in floatArrayOf(-1f, 1f)) {
            val head = Math.toRadians(a.bearing + side * 150.0)
            drawLine(Color(a.color), tip, Offset(tip.x - sin(head).toFloat() * a.length * 0.3f, tip.y + cos(head).toFloat() * a.length * 0.3f), pen, StrokeCap.Round)
        }
    }
}