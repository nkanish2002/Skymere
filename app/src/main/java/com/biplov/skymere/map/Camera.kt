package com.biplov.skymere.map

import kotlin.math.floor
import kotlin.math.pow

/**
 * Where the map looks: the place in the middle of the screen and the zoom. Plain state with no Android types,
 * so its moves are tested on the Java virtual machine (design 4.5). The moves never throw, save that [zoomBy]
 * refuses a zoom change that is not a number, and each answer is meant to be kept on the map by [clamped], which
 * the map's gestures call after every move.
 *
 * The zoom is free within the limits of the tile source, [MIN_ZOOM] to [MAX_ZOOM]: one level doubles the scale,
 * so the whole map is [TileLoader.TILE_PX] times two to the zoom pixels wide.
 */
data class Camera(val centerLat: Double, val centerLon: Double, val zoom: Double) {

    /**
     * The camera moved across the ground by a distance on the screen, [dxScreenPx] east and [dyScreenPx]
     * south: the middle of the screen travels that way. A drag of the map goes the other way, since the ground
     * under the fingers follows them and the middle of the screen is left behind. The pixels are worth what
     * they are at [zoom], changed through [Geo]: one tile is 256 pixels at an integer zoom and more between
     * them. [Geo] clamps the latitude and wraps the longitude, so a pan over the pole stops where the
     * projection ends, and a pan across the antimeridian comes out on the other side. The zoom does not change.
     */
    fun offsetBy(dxScreenPx: Double, dyScreenPx: Double, zoom: Double): Camera {
        val z = referenceZoom(zoom)
        val pixelsPerTile = TileLoader.TILE_PX * 2.0.pow(zoom - z)
        val p = Geo.project(centerLat, centerLon, z)
        val q = Geo.unproject(p.x + dxScreenPx / pixelsPerTile, p.y + dyScreenPx / pixelsPerTile, z)
        return Camera(q.lat, q.lon, this.zoom)
    }

    /**
     * The camera zoomed by [factor] levels about the anchor, so that the anchor stays where it is on the
     * screen: 1.0 zooms in by one level, the map doubling in scale, and -1.0 zooms out by one. The middle of
     * the screen moves towards the anchor as the scale grows, counted in the tile units of [Geo], which is
     * what keeps the ground under the fingers under them in a pinch (design 4.5). An anchor across the
     * antimeridian from the middle is taken the short way round.
     *
     * The zoom is left as it comes. [clamped] keeps it inside the limits, and a zoom that would pass one of
     * them is to be cut back to the limit before this is called, so that the anchor stays still there too;
     * the map's gestures do that.
     */
    fun zoomBy(factor: Double, anchorLat: Double, anchorLon: Double): Camera {
        require(factor.isFinite()) { "a zoom change of $factor is not a number" }
        if (factor == 0.0) return this
        val z = referenceZoom(zoom)
        val side = Geo.tilesPerSide(z).toDouble()
        val c = Geo.project(centerLat, centerLon, z)
        val a = Geo.project(anchorLat, anchorLon, z)
        // The anchor next to the middle, not a world away when the two sit on either side of the antimeridian.
        val ax = when {
            a.x - c.x > side / 2 -> a.x - side
            a.x - c.x < -side / 2 -> a.x + side
            else -> a.x
        }
        val grown = 2.0.pow(factor)
        val q = Geo.unproject(ax + (c.x - ax) / grown, a.y + (c.y - a.y) / grown, z)
        return Camera(q.lat, q.lon, zoom + factor)
    }

    /**
     * The camera kept on the map: the latitude within [Geo.MAX_LAT], where the projection ends, the longitude
     * wrapped so the map has no edge left or right, and the zoom within [MIN_ZOOM] and [MAX_ZOOM]. A zoom that
     * is not a number is taken as the lowest.
     */
    fun clamped(): Camera {
        val z = if (zoom.isNaN()) MIN_ZOOM else zoom.coerceIn(MIN_ZOOM, MAX_ZOOM)
        return Camera(Geo.clampLat(centerLat), Geo.wrapLon(centerLon), z)
    }

    /** The whole-number zoom [Geo] counts the tile units at for [zoom]: the one below it, kept where [Geo] works. */
    private fun referenceZoom(zoom: Double): Int = floor(zoom).coerceIn(0.0, GEO_MAX_ZOOM).toInt()

    companion object {
        /** The lowest zoom: the whole map in one tile. */
        const val MIN_ZOOM = 0.0
        /** The highest zoom, the limit of the tile source. */
        val MAX_ZOOM: Double = TileSource.MAX_ZOOM.toDouble()
        /** The highest zoom [Geo] works at, its own limit; a camera is never drawn there. */
        private const val GEO_MAX_ZOOM = 30.0
    }
}
