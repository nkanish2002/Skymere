package com.biplov.skymere.map

import com.biplov.skymere.BuildConfig
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Where the map's tiles come from, in one place: the address, the name the app gives the tile server, and the
 * zoom the map stops at. A change of source is a change to the constants here, since nothing else knows the address.
 *
 * OpenStreetMap's tile policy asks for a `User-Agent` that names the app and tells how to reach its author. It
 * forbids `Cache-Control` and `Pragma` headers on requests, so none is sent.
 */
object TileSource {
    /** The address of a tile in the form the tile server documents: `{z}` is the zoom, `{x}` the column, `{y}` the row. */
    const val PATTERN = "https://tile.openstreetmap.org/{z}/{x}/{y}.png"
    /** The app's repository, for the tile server's operator, who may need to contact the app's author. */
    const val HOME = "https://github.com/nkanish2002/Skymere"
    /** The last zoom the map asks for. The server goes up to 19, but tiles above 16 are sparse and many load blank. */
    const val MAX_ZOOM = 16
    /** What the tile server sees in every request: the app, its version, and where its author can be reached. */
    val AGENT = "Skymere/${BuildConfig.VERSION_NAME} (+$HOME)"

    /**
     * The address of column [x], row [y] at [zoom]. Columns wrap around the map, so the column after the last one
     * is the first. A zoom past [MAX_ZOOM] and a row off the map are refused, because no such tile exists: the
     * rows cover only the latitudes [Geo] allows.
     */
    fun url(zoom: Int, x: Int, y: Int): String {
        require(zoom in 0..MAX_ZOOM) { "zoom $zoom is past the map's limit of $MAX_ZOOM" }
        val side = Geo.tilesPerSide(zoom)
        require(y in 0 until side) { "row $y is off the map at zoom $zoom" }
        return PATTERN.replace("{z}", "$zoom").replace("{x}", "${Math.floorMod(x, side)}").replace("{y}", "$y")
    }

    /**
     * One request as text: the address on the first line, then one header per line. The app's name is on every
     * request. Given the [etag] and the [modified] time of an earlier answer, the server sends the tile only when
     * it changed since; otherwise it answers 304 and the tile on hand is kept.
     */
    fun request(zoom: Int, x: Int, y: Int, etag: String? = null, modified: String? = null): String = buildString {
        append(url(zoom, x, y)); append("\nUser-Agent: ").append(AGENT)
        if (etag != null) append("\nIf-None-Match: ").append(etag)
        if (modified != null) append("\nIf-Modified-Since: ").append(modified)
    }

    /**
     * Asks for what [request] describes and returns what the server answered, as text: the status code on the
     * first line, one header per line after, an empty line, then the tile. The tile's bytes are kept as they are,
     * one character for each, so a file holds them unchanged. Calls block, so never call it on the interface thread.
     */
    fun fetch(request: String): String {
        val lines = request.split('\n')
        val c = URL(lines[0]).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10_000; c.readTimeout = 15_000
            for (h in lines.drop(1)) c.setRequestProperty(h.substringBefore(": "), h.substringAfter(": "))
            val out = StringBuilder().append(c.responseCode) // the number itself, not StringBuilder's capacity of that size
            for (name in KEPT) c.getHeaderField(name)?.let { out.append('\n').append(name).append(": ").append(it) }
            out.append("\n\n")
            if (c.responseCode == 200) out.append(String(read(c), Charsets.ISO_8859_1))
            return out.toString()
        } finally { c.disconnect() }
    }

    private fun read(c: HttpURLConnection): ByteArray {
        val out = ByteArrayOutputStream(); val part = ByteArray(8192)
        c.inputStream.use { s -> while (true) { val n = s.read(part); if (n < 0) break; out.write(part, 0, n); if (out.size() > 1_000_000) throw IOException("Tile too large") } }
        return out.toByteArray()
    }

    /** The headers that decide how long a tile stays fresh and how it is checked later; the rest are dropped. */
    private val KEPT = listOf("ETag", "Last-Modified", "Cache-Control", "Expires")
}
