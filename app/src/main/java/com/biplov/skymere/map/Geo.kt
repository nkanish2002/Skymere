package com.biplov.skymere.map

import kotlin.math.PI
import kotlin.math.asinh
import kotlin.math.atan
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sinh
import kotlin.math.sqrt
import kotlin.math.tan

/** A place on the ground, in degrees. */
data class LatLon(val lat: Double, val lon: Double)

/** A place in tile units, fractions allowed. The whole map is one square of these. */
data class TilePoint(val x: Double, val y: Double)

/** A whole tile. x counts east and y south from the top-left of the map. */
data class TileXY(val x: Int, val y: Int)

/**
 * What a view covers on the ground, in degrees.
 * When [west] is east of [east] the view crosses the antimeridian.
 */
data class Bounds(val north: Double, val south: Double, val west: Double, val east: Double) {
    /** The width in degrees, measured east from [west], so a crossing view measures over the antimeridian. A view with no width covers the whole circle. */
    val lonSpan: Double get() {
        var span = (east - west) % 360.0
        if (span < 0) span += 360.0
        return if (span == 0.0) 360.0 else span
    }
}

/**
 * The map geometry: Web Mercator projection both ways, the tiles a view covers, and the grid of points
 * for one Open-Meteo call. Pure mathematics with no Android types, so it is tested on the Java virtual machine.
 */
object Geo {
    /** The latitude where the projection ends, atan(sinh(pi)) in degrees, about 85.05. Tiles past it do not exist. */
    const val MAX_LAT = 85.05112877980659

    /** The most places Open-Meteo takes in one request. */
    const val MAX_POINTS = 1000

    /** How many tiles the map is on a side at [zoom]: two to the power [zoom]. */
    fun tilesPerSide(zoom: Int): Int {
        require(zoom in 0..30) { "zoom $zoom is outside the map" }
        return 2.0.pow(zoom.toDouble()).toInt()
    }

    /** Latitude kept inside [MAX_LAT], where the projection ends. */
    fun clampLat(lat: Double): Double = lat.coerceIn(-MAX_LAT, MAX_LAT)

    /** Longitude wrapped to [-180, 180), so 180 becomes -180 and the map has no edge left or right. */
    fun wrapLon(lon: Double): Double {
        var wrapped = (lon + 180.0) % 360.0
        if (wrapped < 0) wrapped += 360.0
        return wrapped - 180.0
    }

    /**
     * The place in tile units at [zoom]: x grows east and y south. Latitude past the limit is clamped and
     * longitude wraps, so the answer is always on the map.
     */
    fun project(lat: Double, lon: Double, zoom: Int): TilePoint {
        val n = tilesPerSide(zoom)
        val latRad = clampLat(lat) * PI / 180.0
        return TilePoint((wrapLon(lon) + 180.0) / 360.0 * n, (0.5 - asinh(tan(latRad)) / (2.0 * PI)) * n)
    }

    /** The place at tile units [x], [y] at [zoom], within the latitude limit. */
    fun unproject(x: Double, y: Double, zoom: Int): LatLon {
        val n = tilesPerSide(zoom)
        val latRad = atan(sinh(PI * (1.0 - 2.0 * y / n)))
        return LatLon(clampLat(latRad * 180.0 / PI), wrapLon(x / n * 360.0 - 180.0))
    }

    /**
     * The tile that holds the place at [zoom]. A point past the south limit gives the last row, so the tile
     * is always on the map.
     */
    fun tileOf(lat: Double, lon: Double, zoom: Int): TileXY {
        val n = tilesPerSide(zoom)
        val p = project(lat, lon, zoom)
        return TileXY(floor(p.x).toInt().coerceIn(0, n - 1), floor(p.y).toInt().coerceIn(0, n - 1))
    }

    /**
     * The tiles a view covers at [zoom], the north row first and the west column first, x wrapping at the
     * antimeridian. A view counts the tile its east edge falls in, and a view as wide as the map covers
     * every column.
     */
    fun tilesCovering(view: Bounds, zoom: Int): List<TileXY> {
        val n = tilesPerSide(zoom)
        val westX = (wrapLon(view.west) + 180.0) / 360.0 * n
        val spanTiles = view.lonSpan / 360.0 * n
        val x0 = floor(westX).toInt()
        val columns = if (spanTiles >= n) n else min(n, floor(westX + spanTiles).toInt() - x0 + 1)
        val y0 = tileOf(view.north, 0.0, zoom).y
        val y1 = tileOf(view.south, 0.0, zoom).y
        val tiles = ArrayList<TileXY>(columns * (y1 - y0 + 1))
        for (y in y0..y1) for (i in 0 until columns) tiles += TileXY((x0 + i) % n, y)
        return tiles
    }

    /**
     * The points of one Open-Meteo call for a view: rows run north to south and columns west to east, both
     * edges included, so a grid of 5 by 5 points is 25 places. A single row or column sits at the middle of
     * the view. At most [MAX_POINTS] points; a larger grid is reduced to fit, keeping its shape.
     */
    fun gridForView(view: Bounds, columns: Int, rows: Int): List<LatLon> {
        require(columns >= 1 && rows >= 1) { "a grid needs at least one row and one column" }
        var cols = columns
        var rowCount = rows
        if (cols.toLong() * rowCount > MAX_POINTS) {
            cols = min(cols, max(1, sqrt(MAX_POINTS * cols.toDouble() / rowCount).toInt()))
            rowCount = min(rowCount, max(1, MAX_POINTS / cols))
            cols = min(cols, max(1, MAX_POINTS / rowCount))
        }
        val north = clampLat(view.north)
        val south = clampLat(view.south)
        val points = ArrayList<LatLon>(cols * rowCount)
        for (i in 0 until rowCount) {
            val lat = if (rowCount == 1) (north + south) / 2 else north - (north - south) * i / (rowCount - 1)
            for (j in 0 until cols) {
                val lon = if (cols == 1) view.west + view.lonSpan / 2 else view.west + view.lonSpan * j / (cols - 1)
                points += LatLon(lat, wrapLon(lon))
            }
        }
        return points
    }
}