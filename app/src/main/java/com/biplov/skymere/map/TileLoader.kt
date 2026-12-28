package com.biplov.skymere.map

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.floor
import kotlin.math.min

/**
 * Fetches the tiles a view needs and decodes them off the interface thread, two downloads at a time as the tile
 * policy asks (design 4.4), and never twice: a tile that is already being fetched is waited for, not asked for
 * again, so a redraw or a quick pan cannot hammer the server — S2's cache has no backoff of its own, and this is
 * where the one-fetch-at-a-time rule lives. Bytes that are not a picture are a missing tile, not a crash
 * (design 4.3): a 200 whose body is not a PNG is cache content the decoder reads as null. When the server cannot
 * be reached, [TileCache] hands back the stale tile it holds, and that is drawn as it is. Nothing here throws: a
 * tile that cannot be had comes back with a null picture, and the map draws its placeholder there.
 */
class TileLoader(private val cache: TileCache, private val io: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(DOWNLOADS)) {
    /** One tile of a view as the map draws it: the picture, or null when the tile is missing, damaged, or not yet loaded. */
    data class Tile(val x: Int, val y: Int, val image: Bitmap?)

    /** One tile's address, the key the one-fetch-at-a-time rule goes by. */
    private data class Key(val zoom: Int, val x: Int, val y: Int)

    /** The locks of the tiles being fetched now, so that however many loads ask, one tile is fetched once at a time. */
    private val locks = ConcurrentHashMap<Key, Any>()

    /**
     * The tiles a view covers at [zoom], the north row first and the west column first as [Geo.tilesCovering]
     * orders them, but bounded to [MAX_TILES]. The S1 review note asks that the view passed in be bounded: a
     * whole-world view at zoom 16 covers 65536 tiles a side, and [Geo.tilesCovering] would build a list of them
     * before anything could stop it. So the columns and rows are counted first and capped through the cache's own
     * memory window, keeping the north-west corner of the view; a view wider than the cap shows part of itself and
     * leaves the rest a placeholder until S4's camera keeps views within reason. A view whose south edge is north
     * of its north edge covers nothing. The zoom is clamped to the map's limits, and the latitude and longitude
     * are clamped and wrapped by [Geo], so no answer can leave the map.
     */
    fun tilesFor(view: Bounds, zoom: Int): List<TileXY> {
        val z = zoom.coerceIn(0, TileSource.MAX_ZOOM)
        val n = Geo.tilesPerSide(z)
        // The same numbers Geo.tilesCovering computes, taken before it builds any list.
        val westX = (Geo.wrapLon(view.west) + 180.0) / 360.0 * n
        val spanTiles = view.lonSpan / 360.0 * n
        val x0 = floor(westX).toInt()
        val columns = if (spanTiles >= n) n else min(n, floor(westX + spanTiles).toInt() - x0 + 1)
        val y0 = Geo.tileOf(view.north, 0.0, z).y
        val rows = Geo.tileOf(view.south, 0.0, z).y - y0 + 1
        val total = if (rows <= 0 || columns <= 0) 0 else minOf(columns.toLong() * rows, MAX_TILES.toLong()).toInt()
        val tiles = ArrayList<TileXY>(total)
        var y = y0
        while (tiles.size < total) {
            val inRow = min(columns, total - tiles.size)
            for (i in 0 until inRow) tiles += TileXY(Math.floorMod(x0 + i, n), y)
            y++
        }
        return tiles
    }

    /**
     * The tiles of [view] at [zoom] as pictures, in the order [tilesFor] gives them, fetched and decoded two at a
     * time off the interface thread. Tiles already in the cache come from it without a fetch. Nothing throws.
     */
    suspend fun load(view: Bounds, zoom: Int): List<Tile> = load(tilesFor(view, zoom), zoom)

    /** The [tiles] named, as pictures, however they were found. This is the half [MapCanvas] calls after showing its placeholders. */
    suspend fun load(tiles: List<TileXY>, zoom: Int): List<Tile> {
        val z = zoom.coerceIn(0, TileSource.MAX_ZOOM)
        return coroutineScope { tiles.map { t -> async(io) { Tile(t.x, t.y, picture(t.x, t.y, z)) } }.awaitAll() }
    }

    /**
     * One tile's bytes, fetched at most once at a time however many loads ask for it, then decoded. The lock is
     * held across the blocking [TileCache.tile], so the second asker waits and is then served from the cache's
     * memory rather than over the network; when the fetch failed, the asker tries once itself, which is the cache
     * failing again, not a retry loop.
     */
    private suspend fun picture(x: Int, y: Int, zoom: Int): Bitmap? = try {
        val held = locks.computeIfAbsent(Key(zoom, x, y)) { Any() }
        val bytes = synchronized(held) { try { cache.tile(zoom, x, y) } catch (e: Exception) { null } }
        decode(bytes)
    } catch (e: Exception) { null }

    /** Bytes as a picture, or null when they are not one: a body that is not a PNG is a missing tile (design 4.3). */
    private fun decode(bytes: ByteArray?): Bitmap? = try {
        if (bytes == null || bytes.isEmpty()) null else BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    } catch (e: Exception) { null }

    companion object {
        /** The most downloads at once. The tile policy asks for few, where osmdroid allows up to 12 (design 4.4). */
        const val DOWNLOADS = 2
        /**
         * The most tiles one view loads: the cache's memory window (watchpoint 9), a quarter of a megabyte decoded
         * each. A whole-world view at zoom 16 must not allocate its 46 thousand tiles, so this cap is where the
         * view's columns and rows stop growing.
         */
        const val MAX_TILES = TileCache.MEMORY
        /** A tile's side in pixels. The map draws each one at its own size, unscaled (design 4.5). */
        const val TILE_PX = 256
    }
}